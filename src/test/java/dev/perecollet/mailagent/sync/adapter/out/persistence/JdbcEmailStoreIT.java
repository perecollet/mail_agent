package dev.perecollet.mailagent.sync.adapter.out.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.perecollet.mailagent.TestcontainersConfiguration;
import dev.perecollet.mailagent.sync.application.port.out.EmailStore;
import dev.perecollet.mailagent.sync.domain.Direction;
import dev.perecollet.mailagent.sync.domain.EmailRecord;
import dev.perecollet.mailagent.sync.domain.ExtractionStatus;
import dev.perecollet.mailagent.sync.domain.FetchedAttachment;
import dev.perecollet.mailagent.sync.domain.FlagState;
import dev.perecollet.mailagent.sync.domain.FolderCursor;
import dev.perecollet.mailagent.sync.domain.FolderRef;
import dev.perecollet.mailagent.sync.domain.FolderRole;
import dev.perecollet.mailagent.sync.domain.MessageIds;
import java.sql.Array;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.jdbc.test.autoconfigure.JdbcTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Not wrapped in a test transaction, so that the store's own commits and rollbacks are what is observed. */
@JdbcTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import({JdbcEmailStore.class, TestcontainersConfiguration.class})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class JdbcEmailStoreIT {

    private static final String ACCOUNT = "test";
    private static final long UID_VALIDITY = 100L;
    private static final Instant SENT_AT = Instant.parse("2026-03-01T09:15:00Z");
    private static final Instant RECEIVED_AT = Instant.parse("2026-03-01T09:15:07Z");

    @Autowired
    private EmailStore store;

    @Autowired
    private JdbcClient jdbc;

    private long inboxId;
    private long sentId;

    @BeforeEach
    void seedFolders() {
        jdbc.sql("TRUNCATE email_attachment, email, sync_run, mail_folder, mail_account CASCADE").update();
        jdbc.sql("INSERT INTO mail_account (id) VALUES (?)").param(ACCOUNT).update();
        inboxId = seedFolder("INBOX", FolderRole.INBOX);
        sentId = seedFolder("Sent", FolderRole.SENT);
    }

    @Test
    void reinsertingABatchCreatesNoDuplicatesAndLeavesStoredRowsUnchanged() {
        List<EmailRecord> batch = List.of(
                email(inboxId, UID_VALIDITY, 1, "First subject", List.of(pdf("2"))),
                email(inboxId, UID_VALIDITY, 2, "Second subject", List.of()));
        store.storeBatch(batch, cursor(inboxId, UID_VALIDITY, 2));
        List<Long> ids = emailIds();

        store.storeBatch(batch, cursor(inboxId, UID_VALIDITY, 2));
        store.storeBatch(
                List.of(email(inboxId, UID_VALIDITY, 1, "Changed subject", List.of(pdf("2"), pdf("3")))),
                cursor(inboxId, UID_VALIDITY, 2));

        assertThat(emailIds()).isEqualTo(ids).hasSize(2);
        assertThat(jdbc.sql("SELECT subject FROM email ORDER BY uid").query(String.class).list())
                .containsExactly("First subject", "Second subject");
        assertThat(jdbc.sql("SELECT part_path FROM email_attachment").query(String.class).list())
                .containsExactly("2");
    }

    @Test
    void naturalKeyIncludesFolderAndUidValidity() {
        store.storeBatch(List.of(email(inboxId, UID_VALIDITY, 1, "a", List.of())), cursor(inboxId, UID_VALIDITY, 1));
        store.storeBatch(List.of(email(sentId, UID_VALIDITY, 1, "b", List.of())), cursor(sentId, UID_VALIDITY, 1));
        store.resetFolder(cursor(inboxId, 200, 0));
        store.storeBatch(List.of(email(inboxId, 200, 1, "c", List.of())), cursor(inboxId, 200, 1));

        assertThat(emailIds()).hasSize(3);
    }

    @Test
    void storesEveryColumnIncludingArrays() throws SQLException {
        store.storeBatch(
                List.of(email(inboxId, UID_VALIDITY, 7, "Re: Quarterly report", List.of())),
                cursor(inboxId, UID_VALIDITY, 7));

        Map<String, Object> row = jdbc.sql("SELECT * FROM email").query().singleRow();

        assertThat(row)
                .containsEntry("account_id", ACCOUNT)
                .containsEntry("folder_id", inboxId)
                .containsEntry("uid_validity", UID_VALIDITY)
                .containsEntry("uid", 7L)
                .containsEntry("message_id", "msg-7@example.com")
                .containsEntry("in_reply_to", "parent@example.com")
                .containsEntry("direction", "INBOUND")
                .containsEntry("from_address", "sender@example.org")
                .containsEntry("from_name", "José Ejemplo")
                .containsEntry("subject", "Re: Quarterly report")
                .containsEntry("subject_normalized", "quarterly report")
                .containsEntry("is_seen", true)
                .containsEntry("is_provider_important", false)
                .containsEntry("has_list_unsubscribe", true)
                .containsEntry("has_attachments", false)
                .containsEntry("body_text", "Full body with quoted history")
                .containsEntry("body_stripped", "La reunión será en Córdoba")
                .containsEntry("body_truncated", true)
                .containsEntry("attachment_text", null)
                .containsEntry("deleted_at", null);
        assertThat(row.get("flags_synced_at")).isNotNull();
        assertThat(array(row.get("references_ids"))).containsExactly("root@example.com", "parent@example.com");
        assertThat(array(row.get("to_addresses"))).containsExactly("me@example.com", "other@example.com");
        assertThat(array(row.get("cc_addresses"))).containsExactly("copy,with comma@example.com");
        assertThat(instant("sent_at")).isEqualTo(SENT_AT);
        assertThat(instant("received_at")).isEqualTo(RECEIVED_AT);
        assertThat(jdbc.sql("SELECT count(*) FROM email WHERE references_ids @> ARRAY['root@example.com']")
                        .query(Long.class).single())
                .isOne();
    }

    @Test
    void storesRandomThreadIdsOfTheMaximumLengthAndDropsLongerOnes() throws SQLException {
        Random random = new Random(49);
        String longest = randomId(random, MessageIds.MAX_ID_LENGTH);
        String tooLong = randomId(random, MessageIds.MAX_ID_LENGTH + 1);
        String references = IntStream.range(0, EmailRecord.MAX_REFERENCES)
                .mapToObj(i -> "<" + randomId(random, MessageIds.MAX_ID_LENGTH) + ">")
                .collect(Collectors.joining(" "));
        EmailRecord base = email(inboxId, UID_VALIDITY, 1, "long ids", List.of());
        EmailRecord longIds = new EmailRecord(
                ACCOUNT, inboxId, UID_VALIDITY, 1, MessageIds.normalize("<" + longest + ">"),
                MessageIds.normalize("<" + tooLong + ">"), MessageIds.parseReferences(references),
                base.direction(), base.fromAddress(), base.fromName(), base.toAddresses(), base.ccAddresses(),
                base.subject(), base.subjectNormalized(), base.sentAt(), base.receivedAt(), false, false, false,
                base.bodyText(), base.bodyStripped(), false, null, List.of());

        store.storeBatch(List.of(longIds), cursor(inboxId, UID_VALIDITY, 1));

        Map<String, Object> row = jdbc.sql("SELECT * FROM email").query().singleRow();
        assertThat(row).containsEntry("message_id", longest).containsEntry("in_reply_to", null);
        assertThat(array(row.get("references_ids"))).hasSize(EmailRecord.MAX_REFERENCES);
        assertThat(storedCursor(inboxId)).isEqualTo("100:1");
    }

    @Test
    void storesNullsAndEmptyArrays() throws SQLException {
        EmailRecord bare = new EmailRecord(
                ACCOUNT, inboxId, UID_VALIDITY, 1, null, null, List.of(), Direction.OUTBOUND, null, null,
                List.of(), List.of(), null, null, null, RECEIVED_AT, false, false, false, null, null, false, null,
                List.of());

        store.storeBatch(List.of(bare), cursor(inboxId, UID_VALIDITY, 1));

        Map<String, Object> row = jdbc.sql("SELECT * FROM email").query().singleRow();
        assertThat(row)
                .containsEntry("direction", "OUTBOUND")
                .containsEntry("message_id", null)
                .containsEntry("sent_at", null)
                .containsEntry("subject", null);
        assertThat(array(row.get("references_ids"))).isEmpty();
        assertThat(array(row.get("to_addresses"))).isEmpty();
        assertThat(array(row.get("cc_addresses"))).isEmpty();
    }

    @Test
    void searchVectorCoversSubjectSenderBodyAndAttachmentTextIgnoringAccents() {
        store.storeBatch(
                List.of(email(inboxId, UID_VALIDITY, 1, "Información trimestral", List.of(pdf("2")))),
                cursor(inboxId, UID_VALIDITY, 1));

        assertThat(matches("informacion")).isOne();
        assertThat(matches("jose")).isOne();
        assertThat(matches("reunion cordoba")).isOne();
        assertThat(matches("reunión factura agosto")).isOne();
        assertThat(matches("inexistente")).isZero();
    }

    @Test
    void storesAttachmentMetadata() {
        FetchedAttachment logo = FetchedAttachment.withoutText(
                "1.2", null, "image/png", null, true, ExtractionStatus.SKIPPED);
        FetchedAttachment broken = FetchedAttachment.withoutText(
                "3", "broken.pdf", "application/pdf", 12L, false, ExtractionStatus.FAILED);

        store.storeBatch(
                List.of(
                        email(inboxId, UID_VALIDITY, 1, "with files", List.of(logo, pdf("2"), broken)),
                        email(inboxId, UID_VALIDITY, 2, "inline only", List.of(logo))),
                cursor(inboxId, UID_VALIDITY, 2));

        assertThat(jdbc.sql("""
                        SELECT a.part_path, a.file_name, a.content_type, a.size_bytes, a.is_inline, a.extraction_status
                          FROM email_attachment a JOIN email e ON e.id = a.email_id
                         WHERE e.uid = 1 ORDER BY a.part_path
                        """)
                        .query((rs, n) -> "%s|%s|%s|%s|%s|%s".formatted(
                                rs.getString(1), rs.getString(2), rs.getString(3), rs.getObject(4),
                                rs.getBoolean(5), rs.getString(6)))
                        .list())
                .containsExactly(
                        "1.2|null|image/png|null|true|SKIPPED",
                        "2|factura_agosto.pdf|application/pdf|2048|false|DONE",
                        "3|broken.pdf|application/pdf|12|false|FAILED");
        assertThat(jdbc.sql("SELECT has_attachments FROM email ORDER BY uid").query(Boolean.class).list())
                .containsExactly(true, false);
    }

    @Test
    void cursorIsStoredAndNeverMovesBackwards() {
        store.storeBatch(List.of(), cursor(inboxId, UID_VALIDITY, 10));
        assertThat(storedCursor(inboxId)).isEqualTo("100:10");

        store.storeBatch(
                List.of(email(inboxId, UID_VALIDITY, 4, "late", List.of())), cursor(inboxId, UID_VALIDITY, 4));
        assertThat(storedCursor(inboxId)).isEqualTo("100:10");

        store.storeBatch(List.of(), cursor(inboxId, UID_VALIDITY, 12));
        assertThat(storedCursor(inboxId)).isEqualTo("100:12");
        assertThat(storedCursor(sentId)).isEqualTo("null:0");
        assertThat(jdbc.sql("SELECT count(*) FROM mail_folder WHERE last_synced_at IS NOT NULL")
                        .query(Long.class).single())
                .isZero();
    }

    @Test
    void resetFolderMarksOnlyOldUidValidityEmailsOfThatFolderAndResetsTheCursor() {
        store.storeBatch(
                List.of(
                        email(inboxId, UID_VALIDITY, 1, "old", List.of()),
                        email(inboxId, UID_VALIDITY, 2, "old", List.of())),
                cursor(inboxId, UID_VALIDITY, 2));
        store.storeBatch(List.of(email(sentId, UID_VALIDITY, 1, "other", List.of())), cursor(sentId, UID_VALIDITY, 1));

        int marked = store.resetFolder(cursor(inboxId, 200, 0));
        store.storeBatch(List.of(email(inboxId, 200, 1, "new", List.of())), cursor(inboxId, 200, 1));

        assertThat(marked).isEqualTo(2);
        assertThat(jdbc.sql("SELECT subject FROM email WHERE deleted_at IS NOT NULL").query(String.class).list())
                .containsExactly("old", "old");
        assertThat(storedCursor(inboxId)).isEqualTo("200:1");
        assertThat(storedCursor(sentId)).isEqualTo("100:1");

        List<String> deletedAt = deletionTimes();
        assertThat(store.resetFolder(cursor(inboxId, 200, 0))).isZero();
        assertThat(deletionTimes()).isEqualTo(deletedAt);
    }

    @Test
    void storeBatchUnderAnotherUidValidityThanTheStoredOneFailsWithoutWritingAnything() {
        store.storeBatch(List.of(email(inboxId, UID_VALIDITY, 1, "old", List.of())), cursor(inboxId, UID_VALIDITY, 1));
        List<Long> ids = emailIds();
        List<EmailRecord> batch = List.of(email(inboxId, 200, 1, "new", List.of(pdf("2"))));

        assertThatThrownBy(() -> store.storeBatch(batch, cursor(inboxId, 200, 1)))
                .isInstanceOf(IllegalStateException.class);

        assertThat(emailIds()).isEqualTo(ids);
        assertThat(deletionTimes()).containsExactly("-");
        assertThat(jdbc.sql("SELECT count(*) FROM email_attachment").query(Long.class).single()).isZero();
        assertThat(storedCursor(inboxId)).isEqualTo("100:1");
    }

    @Test
    void uidValidityReturningToAnEarlierValueRevivesTheEmailsTheServerReturnsAgain() {
        store.storeBatch(
                List.of(
                        email(inboxId, UID_VALIDITY, 1, "back", List.of(pdf("2"))),
                        email(inboxId, UID_VALIDITY, 2, "gone", List.of())),
                cursor(inboxId, UID_VALIDITY, 2));
        List<Long> ids = emailIds();
        store.resetFolder(cursor(inboxId, 200, 0));
        store.storeBatch(List.of(email(inboxId, 200, 1, "interim", List.of())), cursor(inboxId, 200, 1));

        store.resetFolder(cursor(inboxId, UID_VALIDITY, 0));
        store.storeBatch(
                List.of(email(inboxId, UID_VALIDITY, 1, "changed", List.of(pdf("2"), pdf("3")))),
                cursor(inboxId, UID_VALIDITY, 1));

        assertThat(jdbc.sql("SELECT subject FROM email WHERE deleted_at IS NULL").query(String.class).list())
                .containsExactly("back");
        assertThat(jdbc.sql("SELECT subject FROM email WHERE deleted_at IS NOT NULL ORDER BY id")
                        .query(String.class)
                        .list())
                .containsExactly("gone", "interim");
        assertThat(emailIds()).hasSize(3).startsWith(ids.toArray(Long[]::new));
        assertThat(jdbc.sql("SELECT part_path FROM email_attachment").query(String.class).list())
                .containsExactly("2");
        assertThat(store.liveUids(inboxId, UID_VALIDITY)).containsExactly(1L);
        assertThat(storedCursor(inboxId)).isEqualTo("100:1");
    }

    @Test
    void storeBatchForAMissingFolderFailsWithoutWritingAnything() {
        long missing = sentId + 1000;
        List<EmailRecord> batch = List.of(email(missing, UID_VALIDITY, 1, "valid", List.of(pdf("2"))));

        assertThatThrownBy(() -> store.storeBatch(batch, cursor(missing, UID_VALIDITY, 1)))
                .isInstanceOf(IllegalStateException.class);

        assertThat(emailIds()).isEmpty();
        assertThat(jdbc.sql("SELECT count(*) FROM email_attachment").query(Long.class).single()).isZero();
    }

    @Test
    void aBatchFailingHalfwayPersistsNeitherEmailsNorCursor() {
        EmailRecord valid = email(inboxId, UID_VALIDITY, 1, "valid", List.of(pdf("2")));
        EmailRecord orphan = emailOfAccount("unknown", inboxId, 2);

        assertThatThrownBy(() -> store.storeBatch(List.of(valid, orphan), cursor(inboxId, UID_VALIDITY, 2)))
                .isInstanceOf(DataIntegrityViolationException.class);

        assertThat(emailIds()).isEmpty();
        assertThat(storedCursor(inboxId)).isEqualTo("null:0");
    }

    @Test
    void anEmptyBatchForAMissingFolderFails() {
        assertThatThrownBy(() -> store.storeBatch(List.of(), cursor(sentId + 1000, UID_VALIDITY, 1)))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void rejectsEmailsThatDoNotBelongToTheCursor() {
        List<EmailRecord> otherFolder = List.of(email(sentId, UID_VALIDITY, 1, "other folder", List.of()));
        List<EmailRecord> otherValidity = List.of(email(inboxId, 200, 1, "other validity", List.of()));

        assertThatThrownBy(() -> store.storeBatch(otherFolder, cursor(inboxId, UID_VALIDITY, 1)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> store.storeBatch(otherValidity, cursor(inboxId, UID_VALIDITY, 1)))
                .isInstanceOf(IllegalArgumentException.class);

        assertThat(emailIds()).isEmpty();
        assertThat(storedCursor(inboxId)).isEqualTo("null:0");
    }

    @Test
    void rejectsAnUninitializedCursor() {
        FolderCursor uninitialized =
                FolderCursor.uninitialized(inboxId, ACCOUNT, new FolderRef("INBOX", FolderRole.INBOX));

        assertThatThrownBy(() -> store.storeBatch(List.of(), uninitialized))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> store.resetFolder(uninitialized)).isInstanceOf(IllegalArgumentException.class);

        assertThat(storedCursor(inboxId)).isEqualTo("null:0");
    }

    @Test
    void rejectsAResetCursorWithStoredUidsWithoutWritingAnything() {
        store.storeBatch(List.of(email(inboxId, UID_VALIDITY, 1, "kept", List.of())), cursor(inboxId, UID_VALIDITY, 1));

        assertThatThrownBy(() -> store.resetFolder(cursor(inboxId, 200, 5)))
                .isInstanceOf(IllegalArgumentException.class);

        assertThat(deletionTimes()).containsExactly("-");
        assertThat(storedCursor(inboxId)).isEqualTo("100:1");
    }

    @Test
    void resetFolderForAMissingFolderFails() {
        assertThatThrownBy(() -> store.resetFolder(cursor(sentId + 1000, 200, 0)))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void recentUidsReturnsLiveEmailsReceivedAtOrAfterTheWindowStart() {
        Instant since = Instant.parse("2026-03-10T00:00:00Z");
        store.storeBatch(
                List.of(
                        emailAt(inboxId, UID_VALIDITY, 1, false, since.minusSeconds(1)),
                        emailAt(inboxId, UID_VALIDITY, 2, false, since),
                        emailAt(inboxId, UID_VALIDITY, 3, false, since.plusSeconds(86_400)),
                        emailAt(inboxId, UID_VALIDITY, 4, false, since.plusSeconds(60))),
                cursor(inboxId, UID_VALIDITY, 4));
        storeLiveEmailUnderAnotherUidValidity(emailAt(inboxId, 200, 1, false, since.plusSeconds(60)));
        store.storeBatch(
                List.of(emailAt(sentId, UID_VALIDITY, 1, false, since.plusSeconds(60))), cursor(sentId, UID_VALIDITY, 1));
        jdbc.sql("UPDATE email SET deleted_at = now() WHERE folder_id = ? AND uid_validity = ? AND uid = 4")
                .params(inboxId, UID_VALIDITY)
                .update();

        assertThat(store.recentUids(inboxId, UID_VALIDITY, since)).containsExactlyInAnyOrder(2L, 3L);
        assertThat(store.recentUids(inboxId, UID_VALIDITY, since.plusSeconds(86_401))).isEmpty();
        assertThat(store.recentUids(inboxId, 999, since)).isEmpty();
    }

    @Test
    void updateFlagsChangesTheSeenFlagInBothDirectionsAndCountsOnlyChanges() {
        store.storeBatch(
                List.of(
                        emailAt(inboxId, UID_VALIDITY, 1, true, RECEIVED_AT),
                        emailAt(inboxId, UID_VALIDITY, 2, false, RECEIVED_AT),
                        emailAt(inboxId, UID_VALIDITY, 3, false, RECEIVED_AT)),
                cursor(inboxId, UID_VALIDITY, 3));
        Instant syncedAt = Instant.parse("2030-01-01T00:00:00Z");

        int changed = store.updateFlags(
                inboxId,
                UID_VALIDITY,
                List.of(new FlagState(1, false), new FlagState(2, true), new FlagState(3, false), new FlagState(99, true)),
                syncedAt);

        assertThat(changed).isEqualTo(2);
        assertThat(jdbc.sql("SELECT uid || ':' || is_seen FROM email ORDER BY uid").query(String.class).list())
                .containsExactly("1:false", "2:true", "3:false");
        assertThat(jdbc.sql("SELECT flags_synced_at FROM email ORDER BY uid")
                        .query((rs, n) -> rs.getObject(1, OffsetDateTime.class).toInstant())
                        .list())
                .containsOnly(syncedAt);
        assertThat(store.updateFlags(inboxId, UID_VALIDITY, List.of(new FlagState(2, true)), syncedAt)).isZero();
        assertThat(store.updateFlags(inboxId, UID_VALIDITY, List.of(), syncedAt)).isZero();
    }

    @Test
    void updateFlagsWithADuplicatedUidKeepsTheLastValueAndCountsTheRowOnce() {
        store.storeBatch(
                List.of(
                        emailAt(inboxId, UID_VALIDITY, 1, false, RECEIVED_AT),
                        emailAt(inboxId, UID_VALIDITY, 2, false, RECEIVED_AT)),
                cursor(inboxId, UID_VALIDITY, 2));
        Instant syncedAt = Instant.parse("2030-01-01T00:00:00Z");

        int changed = store.updateFlags(
                inboxId,
                UID_VALIDITY,
                List.of(new FlagState(1, true), new FlagState(1, false), new FlagState(1, true),
                        new FlagState(2, true), new FlagState(2, false)),
                syncedAt);

        assertThat(changed).isOne();
        assertThat(jdbc.sql("SELECT uid || ':' || is_seen FROM email ORDER BY uid").query(String.class).list())
                .containsExactly("1:true", "2:false");
    }

    @Test
    void updateFlagsLeavesDeletedEmailsAndOtherUidValiditiesUntouched() {
        store.storeBatch(
                List.of(
                        emailAt(inboxId, UID_VALIDITY, 1, false, RECEIVED_AT),
                        emailAt(inboxId, UID_VALIDITY, 2, false, RECEIVED_AT)),
                cursor(inboxId, UID_VALIDITY, 2));
        storeLiveEmailUnderAnotherUidValidity(emailAt(inboxId, 200, 1, false, RECEIVED_AT));
        store.storeBatch(
                List.of(emailAt(sentId, UID_VALIDITY, 1, false, RECEIVED_AT)), cursor(sentId, UID_VALIDITY, 1));
        jdbc.sql("UPDATE email SET deleted_at = now() WHERE folder_id = ? AND uid_validity = ? AND uid = 2")
                .params(inboxId, UID_VALIDITY)
                .update();
        Instant syncedAt = Instant.parse("2030-01-01T00:00:00Z");

        int changed = store.updateFlags(
                inboxId, UID_VALIDITY, List.of(new FlagState(1, true), new FlagState(2, true)), syncedAt);

        assertThat(changed).isOne();
        assertThat(jdbc.sql("""
                        SELECT folder_id || ':' || uid_validity || ':' || uid || ':' || is_seen || ':'
                               || (flags_synced_at = ?::timestamptz)
                          FROM email ORDER BY folder_id, uid_validity, uid
                        """)
                        .param(syncedAt.toString())
                        .query(String.class)
                        .list())
                .containsExactlyInAnyOrder(
                        inboxId + ":100:1:true:true",
                        inboxId + ":100:2:false:false",
                        inboxId + ":200:1:false:false",
                        sentId + ":100:1:false:false");
    }

    @Test
    void liveUidsListsTheNonDeletedEmailsOfTheFolderUnderTheUidValidity() {
        store.storeBatch(
                List.of(
                        emailAt(inboxId, UID_VALIDITY, 1, false, RECEIVED_AT),
                        emailAt(inboxId, UID_VALIDITY, 2, false, RECEIVED_AT),
                        emailAt(inboxId, UID_VALIDITY, 3, false, RECEIVED_AT)),
                cursor(inboxId, UID_VALIDITY, 3));
        storeLiveEmailUnderAnotherUidValidity(emailAt(inboxId, 200, 9, false, RECEIVED_AT));
        store.storeBatch(
                List.of(emailAt(sentId, UID_VALIDITY, 7, false, RECEIVED_AT)), cursor(sentId, UID_VALIDITY, 7));
        jdbc.sql("UPDATE email SET deleted_at = now() WHERE folder_id = ? AND uid_validity = ? AND uid = 2")
                .params(inboxId, UID_VALIDITY)
                .update();

        assertThat(store.liveUids(inboxId, UID_VALIDITY)).containsExactlyInAnyOrder(1L, 3L);
        assertThat(store.liveUids(inboxId, 200)).containsExactly(9L);
        assertThat(store.liveUids(inboxId, 999)).isEmpty();
    }

    @Test
    void markDeletedMarksOnlyTheGivenLiveEmailsOfThatFolderAndUidValidity() {
        store.storeBatch(
                List.of(
                        emailAt(inboxId, UID_VALIDITY, 1, false, RECEIVED_AT),
                        emailAt(inboxId, UID_VALIDITY, 2, false, RECEIVED_AT),
                        emailAt(inboxId, UID_VALIDITY, 3, false, RECEIVED_AT)),
                cursor(inboxId, UID_VALIDITY, 3));
        storeLiveEmailUnderAnotherUidValidity(emailAt(inboxId, 200, 1, false, RECEIVED_AT));
        store.storeBatch(
                List.of(emailAt(sentId, UID_VALIDITY, 1, false, RECEIVED_AT)), cursor(sentId, UID_VALIDITY, 1));
        Instant at = Instant.parse("2030-01-01T00:00:00Z");

        int marked = store.markDeleted(inboxId, UID_VALIDITY, List.of(1L, 3L, 99L), at);

        assertThat(marked).isEqualTo(2);
        assertThat(jdbc.sql("""
                        SELECT folder_id || ':' || uid_validity || ':' || uid || ':' || coalesce(deleted_at::text, '-')
                          FROM email ORDER BY folder_id, uid_validity, uid
                        """)
                        .query(String.class)
                        .list())
                .hasSize(5)
                .satisfies(rows -> {
                    assertThat(rows).filteredOn(row -> !row.endsWith(":-")).hasSize(2)
                            .allSatisfy(row -> assertThat(row).startsWith(inboxId + ":100:").contains("2030-01-01"));
                });
        assertThat(store.liveUids(inboxId, UID_VALIDITY)).containsExactly(2L);
        assertThat(store.liveUids(inboxId, 200)).containsExactly(1L);
        assertThat(store.liveUids(sentId, UID_VALIDITY)).containsExactly(1L);
    }

    @Test
    void markDeletedIsIdempotentAndKeepsTheFirstDeletionTime() {
        store.storeBatch(
                List.of(emailAt(inboxId, UID_VALIDITY, 1, false, RECEIVED_AT)), cursor(inboxId, UID_VALIDITY, 1));
        Instant first = Instant.parse("2030-01-01T00:00:00Z");

        assertThat(store.markDeleted(inboxId, UID_VALIDITY, List.of(1L), first)).isOne();
        assertThat(store.markDeleted(inboxId, UID_VALIDITY, List.of(1L), first.plusSeconds(3600))).isZero();
        assertThat(store.markDeleted(inboxId, UID_VALIDITY, List.of(), first)).isZero();

        assertThat(jdbc.sql("SELECT deleted_at FROM email")
                        .query((rs, n) -> rs.getObject(1, OffsetDateTime.class).toInstant())
                        .single())
                .isEqualTo(first);
    }

    private long seedFolder(String name, FolderRole role) {
        return jdbc.sql("INSERT INTO mail_folder (account_id, name, role) VALUES (?, ?, ?) RETURNING id")
                .params(ACCOUNT, name, role.name())
                .query(Long.class)
                .single();
    }

    /**
     * Seeds a live email under another UIDVALIDITY than the folder's stored one, a state the store itself never
     * produces (it refuses a different UIDVALIDITY and resetFolder marks the old emails deleted), to prove the
     * queries filter by UIDVALIDITY and not only by {@code deleted_at}. The folder's cursor is left unchanged.
     */
    private void storeLiveEmailUnderAnotherUidValidity(EmailRecord email) {
        Map<String, Object> saved = jdbc.sql("SELECT uid_validity, last_uid FROM mail_folder WHERE id = ?")
                .param(email.folderId())
                .query()
                .singleRow();
        jdbc.sql("UPDATE mail_folder SET uid_validity = NULL, last_uid = 0 WHERE id = ?")
                .param(email.folderId())
                .update();
        store.storeBatch(List.of(email), cursor(email.folderId(), email.uidValidity(), email.uid()));
        jdbc.sql("UPDATE mail_folder SET uid_validity = ?, last_uid = ? WHERE id = ?")
                .params(saved.get("uid_validity"), saved.get("last_uid"), email.folderId())
                .update();
    }

    private static FolderCursor cursor(long folderId, long uidValidity, long lastUid) {
        // The store only uses folderId; the FolderRef role is irrelevant, so every folder (sentId too) is INBOX.
        return new FolderCursor(
                folderId, ACCOUNT, new FolderRef("INBOX", FolderRole.INBOX), uidValidity, lastUid);
    }

    private static EmailRecord email(
            long folderId, long uidValidity, long uid, String subject, List<FetchedAttachment> attachments) {
        boolean hasText = attachments.stream().anyMatch(a -> a.extractedText() != null);
        return new EmailRecord(
                ACCOUNT, folderId, uidValidity, uid, "msg-" + uid + "@example.com", "parent@example.com",
                List.of("root@example.com", "parent@example.com"), Direction.INBOUND, "sender@example.org",
                "José Ejemplo", List.of("me@example.com", "other@example.com"),
                List.of("copy,with comma@example.com"), subject, "quarterly report", SENT_AT, RECEIVED_AT,
                true, false, true, "Full body with quoted history", "La reunión será en Córdoba", true,
                hasText ? "factura agosto pdf" : null, attachments);
    }

    private static EmailRecord emailOfAccount(String accountId, long folderId, long uid) {
        return new EmailRecord(
                accountId, folderId, UID_VALIDITY, uid, null, null, List.of(), Direction.INBOUND, null, null,
                List.of(), List.of(), null, null, null, RECEIVED_AT, false, false, false, null, null, false, null,
                List.of());
    }

    private static EmailRecord emailAt(long folderId, long uidValidity, long uid, boolean seen, Instant receivedAt) {
        EmailRecord base = email(folderId, uidValidity, uid, "subject " + uid, List.of());
        return new EmailRecord(
                base.accountId(), folderId, uidValidity, uid, base.messageId(), base.inReplyTo(), base.referencesIds(),
                base.direction(), base.fromAddress(), base.fromName(), base.toAddresses(), base.ccAddresses(),
                base.subject(), base.subjectNormalized(), base.sentAt(), receivedAt, seen, false, false,
                base.bodyText(), base.bodyStripped(), false, null, List.of());
    }

    /** A lower-case alphanumeric id, which compresses poorly, like a sender-crafted one would. */
    private static String randomId(Random random, int length) {
        String alphabet = "abcdefghijklmnopqrstuvwxyz0123456789";
        StringBuilder id = new StringBuilder(length);
        while (id.length() < length - "@x".length()) {
            id.append(alphabet.charAt(random.nextInt(alphabet.length())));
        }
        return id.append("@x").toString();
    }

    private static FetchedAttachment pdf(String partPath) {
        return FetchedAttachment.withText(
                partPath, "factura_agosto.pdf", "application/pdf", 2048L, false, "Invented invoice text");
    }

    private List<Long> emailIds() {
        return jdbc.sql("SELECT id FROM email ORDER BY id").query(Long.class).list();
    }

    private String storedCursor(long folderId) {
        return jdbc.sql("SELECT uid_validity, last_uid FROM mail_folder WHERE id = ?")
                .param(folderId)
                .query((rs, n) -> rs.getString(1) + ":" + rs.getLong(2))
                .single();
    }

    private List<String> deletionTimes() {
        return jdbc.sql("SELECT coalesce(deleted_at::text, '-') FROM email ORDER BY id").query(String.class).list();
    }

    private long matches(String query) {
        return jdbc.sql("SELECT count(*) FROM email "
                        + "WHERE search_vector @@ websearch_to_tsquery('simple', immutable_unaccent(?))")
                .param(query)
                .query(Long.class)
                .single();
    }

    private Instant instant(String column) {
        return jdbc.sql("SELECT " + column + " FROM email")
                .query((rs, n) -> rs.getObject(1, OffsetDateTime.class).toInstant())
                .single();
    }

    private static String[] array(Object column) throws SQLException {
        return (String[]) ((Array) column).getArray();
    }
}
