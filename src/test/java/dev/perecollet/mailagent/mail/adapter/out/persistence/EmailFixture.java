package dev.perecollet.mailagent.mail.adapter.out.persistence;

import dev.perecollet.mailagent.mail.domain.Direction;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Test-only seeding of the email index by direct SQL. It deliberately knows nothing about the sync context, so the
 * mail adapter is tested against the schema and not against the sync code.
 */
final class EmailFixture {

    private final JdbcClient jdbc;
    private final Map<String, Long> folders = new HashMap<>();
    private long uid;
    private long messageCounter;
    private long partCounter;

    EmailFixture(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Empties the index and its dependants. */
    void reset() {
        jdbc.sql("TRUNCATE email_attachment, email, sync_run, mail_folder, mail_account CASCADE").update();
        folders.clear();
        uid = 0;
        messageCounter = 0;
        partCounter = 0;
    }

    Email email(String subject) {
        return new Email(subject);
    }

    Attachment attachment(long emailId) {
        return new Attachment(emailId);
    }

    private long folderId(String account, String name) {
        jdbc.sql("INSERT INTO mail_account (id) VALUES (:id) ON CONFLICT DO NOTHING").param("id", account).update();
        return folders.computeIfAbsent(account + "/" + name, key -> jdbc.sql("""
                INSERT INTO mail_folder (account_id, name, role) VALUES (:account, :name, 'OTHER') RETURNING id
                """).param("account", account).param("name", name).query(Long.class).single());
    }

    /** A Postgres array literal for {@code CAST(:x AS text[])}. */
    private static String literal(List<String> values) {
        return values.stream()
                .map(v -> '"' + v.replace("\\", "\\\\").replace("\"", "\\\"") + '"')
                .collect(Collectors.joining(",", "{", "}"));
    }

    final class Email {
        private final String subject;
        private String account = "main";
        private String folder = "INBOX";
        private String messageId;
        private boolean noMessageId;
        private String inReplyTo;
        private List<String> references = List.of();
        private String subjectNormalized;
        private Direction direction = Direction.INBOUND;
        private String fromAddress = "sender@example.org";
        private String fromName;
        private List<String> to = List.of("me@example.com");
        private List<String> cc = List.of();
        private Instant receivedAt = Instant.parse("2026-03-10T10:00:00Z");
        private boolean seen;
        private boolean hasAttachments;
        private String body = "plain body";
        private boolean bodyTruncated;
        private String attachmentText;
        private boolean providerImportant;
        private boolean listUnsubscribe;
        private boolean deleted;

        private Email(String subject) {
            this.subject = subject;
        }

        Email account(String account) {
            this.account = account;
            return this;
        }

        Email folder(String folder) {
            this.folder = folder;
            return this;
        }

        Email messageId(String messageId) {
            this.messageId = messageId;
            return this;
        }

        Email noMessageId() {
            this.noMessageId = true;
            return this;
        }

        Email inReplyTo(String id) {
            this.inReplyTo = id;
            return this;
        }

        Email references(String... ids) {
            this.references = List.of(ids);
            return this;
        }

        /** Value of {@code subject_normalized}, used by the thread fallback. */
        Email subjectNormalized(String value) {
            this.subjectNormalized = value;
            return this;
        }

        Email outbound() {
            this.direction = Direction.OUTBOUND;
            return this;
        }

        /** Null models an email without a parseable sender. */
        Email from(String address, String name) {
            this.fromAddress = address;
            this.fromName = name;
            return this;
        }

        Email to(String... addresses) {
            this.to = List.of(addresses);
            return this;
        }

        Email cc(String... addresses) {
            this.cc = List.of(addresses);
            return this;
        }

        Email at(String instant) {
            this.receivedAt = Instant.parse(instant);
            return this;
        }

        Email seen() {
            this.seen = true;
            return this;
        }

        Email withAttachments() {
            this.hasAttachments = true;
            return this;
        }

        Email body(String body) {
            this.body = body;
            return this;
        }

        Email bodyTruncated() {
            this.bodyTruncated = true;
            return this;
        }

        Email attachmentText(String text) {
            this.attachmentText = text;
            return this;
        }

        Email providerImportant() {
            this.providerImportant = true;
            return this;
        }

        Email listUnsubscribe() {
            this.listUnsubscribe = true;
            return this;
        }

        Email deleted() {
            this.deleted = true;
            return this;
        }

        /** Inserts the row and returns its id. */
        long insert() {
            long folderId = folderId(account, folder);
            String id = noMessageId ? null : messageId != null ? messageId : "msg-" + (++messageCounter) + "@example.com";
            return jdbc.sql("""
                    INSERT INTO email (account_id, folder_id, uid_validity, uid, message_id, in_reply_to, references_ids, subject_normalized, direction,
                                       from_address, from_name, to_addresses, cc_addresses, subject, received_at,
                                       is_seen, is_provider_important, has_list_unsubscribe, has_attachments,
                                       body_stripped, body_truncated, attachment_text, deleted_at)
                    VALUES (:account, :folderId, 1, :uid, :messageId, :inReplyTo, CAST(:references AS text[]), :subjectNormalized, :direction,
                            :fromAddress, :fromName, CAST(:to AS text[]), CAST(:cc AS text[]), :subject, :receivedAt,
                            :seen, :important, :unsubscribe, :attachments,
                            :body, :truncated, :attachmentText, :deletedAt)
                    RETURNING id
                    """)
                    .param("account", account)
                    .param("folderId", folderId)
                    .param("uid", ++uid)
                    .param("messageId", id)
                    .param("inReplyTo", inReplyTo)
                    .param("references", literal(references))
                    .param("subjectNormalized", subjectNormalized)
                    .param("direction", direction.name())
                    .param("fromAddress", fromAddress)
                    .param("fromName", fromName)
                    .param("to", literal(to))
                    .param("cc", literal(cc))
                    .param("subject", subject)
                    .param("receivedAt", OffsetDateTime.ofInstant(receivedAt, ZoneOffset.UTC))
                    .param("seen", seen)
                    .param("important", providerImportant)
                    .param("unsubscribe", listUnsubscribe)
                    .param("attachments", hasAttachments)
                    .param("body", body)
                    .param("truncated", bodyTruncated)
                    .param("attachmentText", attachmentText)
                    .param("deletedAt", deleted ? OffsetDateTime.ofInstant(receivedAt, ZoneOffset.UTC) : null)
                    .query(Long.class)
                    .single();
        }
    }

    /** One row of {@code email_attachment}; null name or size model what the sync could not read. */
    final class Attachment {
        private final long emailId;
        private String fileName = "file.pdf";
        private String contentType = "application/pdf";
        private Long sizeBytes = 1024L;
        private boolean inline;
        private String status = "SKIPPED";
        private String part;

        private Attachment(long emailId) {
            this.emailId = emailId;
        }

        Attachment name(String fileName) {
            this.fileName = fileName;
            return this;
        }

        Attachment type(String contentType) {
            this.contentType = contentType;
            return this;
        }

        Attachment size(Long sizeBytes) {
            this.sizeBytes = sizeBytes;
            return this;
        }

        /** IMAP part path; a fresh number by default. */
        Attachment part(String part) {
            this.part = part;
            return this;
        }

        Attachment inline() {
            this.inline = true;
            return this;
        }

        /** DONE, SKIPPED or FAILED. */
        Attachment status(String status) {
            this.status = status;
            return this;
        }

        long insert() {
            return jdbc.sql("""
                    INSERT INTO email_attachment (email_id, part_path, file_name, content_type, size_bytes,
                                                  is_inline, extraction_status)
                    VALUES (:emailId, :part, :name, :type, :size, :inline, :status)
                    RETURNING id
                    """)
                    .param("emailId", emailId)
                    .param("part", part != null ? part : String.valueOf(++partCounter))
                    .param("name", fileName)
                    .param("type", contentType)
                    .param("size", sizeBytes)
                    .param("inline", inline)
                    .param("status", status)
                    .query(Long.class)
                    .single();
        }
    }
}
