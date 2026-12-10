package dev.perecollet.mailagent.mail.adapter.out.persistence;

import dev.perecollet.mailagent.mail.application.port.out.AttachmentRow;
import dev.perecollet.mailagent.mail.application.port.out.EmailQueryRepository;
import dev.perecollet.mailagent.mail.application.port.out.EmailRow;
import dev.perecollet.mailagent.mail.domain.Direction;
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
 * is done by {@code MailQueryService} (design D6).
 *
 * <p>Built in {@code MailConfig}, not component-scanned. {@code ownAddresses} are every address of every
 * configured account: they decide {@link EmailRow#directRecipient()}.
 */
public class JdbcEmailQueryRepository implements EmailQueryRepository {

    private final JdbcClient jdbc;
    private final List<String> ownAddresses;

    /** @throws IllegalArgumentException if no non-blank own address is given */
    public JdbcEmailQueryRepository(JdbcClient jdbc, Collection<String> ownAddresses) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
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
        SearchSql query = SearchSql.of(criteria, zone, ownAddresses);
        return jdbc.sql(query.sql()).params(query.params()).query(JdbcEmailQueryRepository::mapRow).list();
    }

    @Override
    public Optional<EmailRow> findEmail(long id) {
        throw new UnsupportedOperationException("findEmail: not implemented yet (#26)");
    }

    @Override
    public List<AttachmentRow> findAttachments(long emailId) {
        throw new UnsupportedOperationException("findAttachments: not implemented yet (#26)");
    }

    @Override
    public List<EmailRow> findThread(long emailId, int max) {
        throw new UnsupportedOperationException("findThread: not implemented yet (#26)");
    }

    @Override
    public List<EmailRow> findUnanswered(UnansweredCriteria criteria, ZoneId zone, Instant now) {
        throw new UnsupportedOperationException("findUnanswered: not implemented yet (#27)");
    }

    @Override
    public List<EmailRow> findDay(LocalDate date, String account, ZoneId zone) {
        throw new UnsupportedOperationException("findDay: not implemented yet (#28)");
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
