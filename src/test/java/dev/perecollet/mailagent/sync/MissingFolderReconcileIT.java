package dev.perecollet.mailagent.sync;

import static org.assertj.core.api.Assertions.assertThat;

import com.icegreen.greenmail.junit5.GreenMailExtension;
import com.icegreen.greenmail.user.GreenMailUser;
import com.icegreen.greenmail.util.ServerSetupTest;
import dev.perecollet.mailagent.TestcontainersConfiguration;
import dev.perecollet.mailagent.sync.adapter.out.imap.GreenMailImapSettings;
import dev.perecollet.mailagent.sync.adapter.out.imap.ImapSettings;
import dev.perecollet.mailagent.sync.application.port.in.ReconcileMailbox;
import dev.perecollet.mailagent.sync.application.port.in.SyncMailbox;
import dev.perecollet.mailagent.sync.domain.MailAccount;
import dev.perecollet.mailagent.sync.domain.MailAccounts;
import dev.perecollet.mailagent.sync.domain.SyncKind;
import dev.perecollet.mailagent.sync.domain.SyncRunResult;
import jakarta.mail.Flags;
import jakarta.mail.Folder;
import jakarta.mail.Message;
import jakarta.mail.MessagingException;
import jakarta.mail.Session;
import jakarta.mail.Store;
import jakarta.mail.UIDFolder;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeMessage;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.convention.TestBean;

/**
 * Design §5.4 end to end: a configured folder deleted by another client is reconciled only after three consecutive
 * misses, and reconciling never changes the server.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(properties = "mailagent.sync.enabled=false")
class MissingFolderReconcileIT {

    /** Started once for the class, before the Spring context reads its port. */
    @RegisterExtension
    static final GreenMailExtension GREEN_MAIL =
            new GreenMailExtension(ServerSetupTest.IMAP.dynamicPort()).withPerMethodLifecycle(false);

    private static final String ADDRESS = "me@example.com";
    private static final String LOGIN = "me-login";
    private static final String PASSWORD = "invented-password";
    private static final String ARCHIVE = "Archive";

    @DynamicPropertySource
    static void account(DynamicPropertyRegistry registry) {
        registry.add("mailagent.accounts[0].id", () -> "test");
        registry.add("mailagent.accounts[0].host", () -> "127.0.0.1");
        registry.add("mailagent.accounts[0].port", () -> GREEN_MAIL.getImap().getPort());
        registry.add("mailagent.accounts[0].ssl", () -> "false");
        registry.add("mailagent.accounts[0].username", () -> LOGIN);
        registry.add("mailagent.accounts[0].password", () -> PASSWORD);
        registry.add("mailagent.accounts[0].addresses", () -> ADDRESS);
        registry.add("mailagent.accounts[0].folders", () -> "INBOX," + ARCHIVE);
    }

    /** GreenMail serves plain IMAP without STARTTLS, which production settings refuse. */
    @TestBean
    private ImapSettings imapSettings;

    static ImapSettings imapSettings() {
        return GreenMailImapSettings.withoutStartTls();
    }

    @Autowired
    private SyncMailbox syncMailbox;

    @Autowired
    private ReconcileMailbox reconcileMailbox;

    @Autowired
    private MailAccounts accounts;

    @Autowired
    private JdbcClient jdbc;

    @Test
    void aFolderDeletedByAnotherClientIsReconciledAfterThreeMissesAndTheServerIsLeftUnchanged() throws Exception {
        GreenMailUser user = GREEN_MAIL.setUser(ADDRESS, LOGIN, PASSWORD);
        user.deliver(message("Inbox subject"));
        onServer(store -> {
            Folder archive = store.getFolder(ARCHIVE);
            archive.create(Folder.HOLDS_MESSAGES);
            archive.appendMessages(new Message[] {message("Archived one"), message("Archived two")});
        });
        MailAccount account = accounts.find("test").orElseThrow();

        assertThat(syncMailbox.syncAccount(account)).allMatch(SyncRunResult::succeeded);
        assertThat(liveEmails(ARCHIVE)).isEqualTo(2);
        assertThat(liveEmails("INBOX")).isOne();

        // Another client deletes the folder; this session never could (read-only).
        onServer(store -> store.getFolder(ARCHIVE).delete(true));
        Map<String, List<ServerMessage>> before = snapshot();
        assertThat(before).containsOnlyKeys("INBOX");
        assertThat(before.get("INBOX")).singleElement()
                .satisfies(message -> assertThat(message.flags().contains(Flags.Flag.SEEN)).isFalse());

        for (int run = 1; run < 3; run++) {
            assertThat(reconcileMailbox.reconcileAccount(account))
                    .extracting(SyncRunResult::folderId)
                    .containsExactly(folderId("INBOX"));
            assertThat(liveEmails(ARCHIVE)).as("after %d misses", run).isEqualTo(2);
        }

        List<SyncRunResult> third = reconcileMailbox.reconcileAccount(account);

        assertThat(third).hasSize(2);
        assertThat(third.get(1)).satisfies(result -> {
            assertThat(result.folderId()).isEqualTo(folderId(ARCHIVE));
            assertThat(result.kind()).isEqualTo(SyncKind.RECONCILE);
            assertThat(result.succeeded()).isTrue();
            assertThat(result.messagesUpdated()).isEqualTo(2);
        });
        assertThat(liveEmails(ARCHIVE)).isZero();
        assertThat(liveEmails("INBOX")).isOne();
        assertThat(missedReconciles(ARCHIVE)).isEqualTo(3);
        assertThat(missedReconciles("INBOX")).isZero();

        // A fourth run finds nothing left to mark and records no run for the folder.
        assertThat(reconcileMailbox.reconcileAccount(account)).hasSize(1);

        assertThat(snapshot()).isEqualTo(before);
    }

    private long folderId(String name) {
        return jdbc.sql("SELECT id FROM mail_folder WHERE account_id = 'test' AND name = ?")
                .param(name)
                .query(Long.class)
                .single();
    }

    private int liveEmails(String folder) {
        return jdbc.sql("SELECT count(*) FROM email WHERE folder_id = ? AND deleted_at IS NULL")
                .param(folderId(folder))
                .query(Integer.class)
                .single();
    }

    private int missedReconciles(String folder) {
        return jdbc.sql("SELECT missed_reconciles FROM mail_folder WHERE id = ?")
                .param(folderId(folder))
                .query(Integer.class)
                .single();
    }

    private static MimeMessage message(String subject) throws MessagingException {
        MimeMessage message = new MimeMessage(Session.getInstance(new Properties()));
        message.setFrom(new InternetAddress("sender@example.com"));
        message.setRecipient(Message.RecipientType.TO, new InternetAddress(ADDRESS));
        message.setSubject(subject);
        message.setText("Invented body", "utf-8");
        message.saveChanges();
        return message;
    }

    /** {@link Flags} compares system and user flags by value. */
    private record ServerMessage(long uid, Flags flags) {}

    @FunctionalInterface
    private interface StoreAction {
        void run(Store store) throws MessagingException;
    }

    /** An independent connection, not going through the adapter. */
    private static void onServer(StoreAction action) throws MessagingException {
        try (Store store = GREEN_MAIL.getImap().createStore()) {
            store.connect(LOGIN, PASSWORD);
            action.run(store);
        }
    }

    /** Every folder on the server with each message's UID and flags (RECENT left out: the server changes it). */
    private static Map<String, List<ServerMessage>> snapshot() throws MessagingException {
        Map<String, List<ServerMessage>> folders = new TreeMap<>();
        onServer(store -> {
            for (Folder folder : store.getDefaultFolder().list("*")) {
                List<ServerMessage> messages = new ArrayList<>();
                folders.put(folder.getFullName(), messages);
                if ((folder.getType() & Folder.HOLDS_MESSAGES) == 0) {
                    continue;
                }
                folder.open(Folder.READ_ONLY);
                for (Message message : folder.getMessages()) {
                    Flags flags = new Flags(message.getFlags());
                    flags.remove(Flags.Flag.RECENT);
                    messages.add(new ServerMessage(((UIDFolder) folder).getUID(message), flags));
                }
                folder.close(false);
            }
        });
        return folders;
    }
}
