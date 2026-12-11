package dev.perecollet.mailagent.mail.adapter.out.persistence;

import dev.perecollet.mailagent.mail.application.port.out.AttachmentRow;
import dev.perecollet.mailagent.mail.application.port.out.EmailQueryRepository;
import dev.perecollet.mailagent.mail.application.port.out.EmailRow;
import dev.perecollet.mailagent.mail.domain.AttachmentLocation;
import dev.perecollet.mailagent.mail.domain.Direction;
import dev.perecollet.mailagent.mail.domain.PrivacyPolicy;
import dev.perecollet.mailagent.mail.domain.SearchCriteria;
import dev.perecollet.mailagent.mail.domain.UnansweredCriteria;
import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Read-only queries over the email index with explicit Postgres SQL (design D3, §6.1). Rows are raw: redaction
 * is done by {@code MailQueryService} (design D6). {@code privacy} is used only to leave protected emails out of
 * queries driven by model-chosen filters (see {@link SearchSql}, {@link UnansweredSql}, {@link ThreadSql}), so a
 * protected email cannot be used as a search oracle.
 *
 * <p>Built in {@code MailConfig}, not component-scanned. {@code ownAddresses} are every address of every
 * configured account: they decide {@link EmailRow#directRecipient()}.
 */
public class JdbcEmailQueryRepository implements EmailQueryRepository {

    private static final String FIND_EMAIL = """
            SELECT %s,
                   %s,
                   %s
              FROM email e
             WHERE e.id = :id AND e.deleted_at IS NULL
            """.formatted(EmailSql.COLUMNS, EmailSql.FULL_BODY, EmailSql.SIGNALS);

    private static final String FIND_ATTACHMENTS = """
            SELECT a.id, a.email_id, coalesce(a.file_name, '(unnamed)') AS file_name,
                   a.content_type, coalesce(a.size_bytes, 0) AS size_bytes
              FROM email_attachment a
              JOIN email e ON e.id = a.email_id AND e.deleted_at IS NULL
             WHERE a.email_id = :emailId AND NOT a.is_inline
             ORDER BY a.id
            """;

    /** The email's own UIDVALIDITY, not the folder's: a changed one is detected against the server. */
    private static final String FIND_ATTACHMENT_LOCATION = """
            SELECT a.id, e.account_id, f.name AS folder_name, e.uid_validity, e.uid, a.part_path, a.file_name,
                   a.content_type, a.size_bytes
              FROM email_attachment a
              JOIN email e ON e.id = a.email_id AND e.deleted_at IS NULL
              JOIN mail_folder f ON f.id = e.folder_id
             WHERE a.id = :id AND NOT a.is_inline
            """;

    private final JdbcClient jdbc;
    private final List<String> ownAddresses;
    private final PrivacyPolicy privacy;

    /** @throws IllegalArgumentException if no non-blank own address is given */
    public JdbcEmailQueryRepository(JdbcClient jdbc, Collection<String> ownAddresses, PrivacyPolicy privacy) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
        this.privacy = Objects.requireNonNull(privacy, "privacy");
        Objects.requireNonNull(ownAddresses, "ownAddresses");
        this.ownAddresses = ownAddresses.stream()
                .filter(Objects::nonNull)
                .map(address -> address.strip().toLowerCase(Locale.ROOT))
                .filter(address -> !address.isEmpty())
                .distinct()
                .toList();
        if (this.ownAddresses.isEmpty()) {
            throw new IllegalArgumentException("ownAddresses must contain at least one address");
        }
    }

    @Override
    public List<EmailRow> search(SearchCriteria criteria, ZoneId zone) {
        SearchSql query = SearchSql.of(criteria, zone, ownAddresses, privacy);
        return jdbc.sql(query.sql()).params(query.params()).query(JdbcEmailQueryRepository::mapRow).list();
    }

    /** A deleted email is unknown. The body is returned whole; the service cuts it. */
    @Override
    public Optional<EmailRow> findEmail(long id) {
        return jdbc.sql(FIND_EMAIL)
                .param("id", id)
                .param("own", ownAddresses.toArray(String[]::new))
                .query(JdbcEmailQueryRepository::mapRow)
                .optional();
    }

    /** Non-inline attachments of a live email, whatever their extraction status, in part order of ingestion. */
    @Override
    public List<AttachmentRow> findAttachments(long emailId) {
        return jdbc.sql(FIND_ATTACHMENTS)
                .param("emailId", emailId)
                .query((rs, rowNum) -> new AttachmentRow(
                        rs.getLong("id"),
                        rs.getLong("email_id"),
                        rs.getString("file_name"),
                        rs.getString("content_type"),
                        rs.getLong("size_bytes")))
                .list();
    }

    @Override
    public Optional<AttachmentLocation> findAttachmentLocation(long attachmentId) {
        return jdbc.sql(FIND_ATTACHMENT_LOCATION)
                .param("id", attachmentId)
                .query((rs, rowNum) -> new AttachmentLocation(
                        rs.getLong("id"),
                        rs.getString("account_id"),
                        rs.getString("folder_name"),
                        rs.getLong("uid_validity"),
                        rs.getLong("uid"),
                        rs.getString("part_path"),
                        rs.getString("file_name"),
                        rs.getString("content_type"),
                        rs.getObject("size_bytes", Long.class)))
                .optional();
    }

    /**
     * By headers; when they find nothing but the seed, by normalized subject (design §6.1). The seed plus the
     * newest other messages, {@code max} in all, oldest first.
     */
    @Override
    public List<EmailRow> findThread(long emailId, int max) {
        if (max < 1) {
            throw new IllegalArgumentException("max must be positive");
        }
        List<EmailRow> rows = query(ThreadSql.byHeaders(emailId, max, ownAddresses));
        if (rows.size() == 1 && rows.getFirst().id() == emailId) {
            rows = query(ThreadSql.bySubject(emailId, max, ownAddresses, privacy));
        }
        return rows;
    }

    private List<EmailRow> query(ThreadSql thread) {
        return jdbc.sql(thread.sql()).params(thread.params()).query(JdbcEmailQueryRepository::mapRow).list();
    }

    @Override
    public List<EmailRow> findUnanswered(UnansweredCriteria criteria, ZoneId zone, Instant now) {
        UnansweredSql query = UnansweredSql.of(criteria, zone, now, ownAddresses, privacy);
        return jdbc.sql(query.sql()).params(query.params()).query(JdbcEmailQueryRepository::mapRow).list();
    }

    @Override
    public List<EmailRow> findDay(LocalDate date, String account, ZoneId zone) {
        DaySql query = DaySql.of(date, account, zone, ownAddresses);
        return jdbc.sql(query.sql()).params(query.params()).query(JdbcEmailQueryRepository::mapRow).list();
    }

    private static EmailRow mapRow(ResultSet rs, int rowNum) throws SQLException {
        return new EmailRow(
                rs.getLong("id"),
                rs.getString("account_id"),
                Direction.valueOf(rs.getString("direction")),
                rs.getString("from_address"),
                rs.getString("from_name"),
                textArray(rs.getArray("to_addresses")),
                textArray(rs.getArray("cc_addresses")),
                rs.getString("subject"),
                rs.getObject("received_at", OffsetDateTime.class).toInstant(),
                rs.getBoolean("is_seen"),
                rs.getBoolean("has_attachments"),
                rs.getString("body_stripped"),
                rs.getBoolean("body_truncated"),
                rs.getBoolean("is_provider_important"),
                rs.getBoolean("has_list_unsubscribe"),
                rs.getBoolean("direct_recipient"),
                rs.getBoolean("known_correspondent"));
    }

    private static List<String> textArray(Array array) throws SQLException {
        if (array == null) {
            return List.of();
        }
        try {
            Object[] values = (Object[]) array.getArray();
            return values == null
                    ? List.of()
                    : Arrays.stream(values).filter(Objects::nonNull).map(String.class::cast).toList();
        } finally {
            array.free();
        }
    }
}
