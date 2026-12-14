package dev.perecollet.mailagent.sync.adapter.out.imap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.Mockito.mock;

import com.icegreen.greenmail.junit5.GreenMailExtension;
import com.icegreen.greenmail.user.GreenMailUser;
import com.icegreen.greenmail.util.ServerSetupTest;
import dev.perecollet.mailagent.sync.application.port.out.MailServerException;
import dev.perecollet.mailagent.sync.domain.SyncFailureReason;
import dev.perecollet.mailagent.sync.application.port.out.MailboxSession;
import dev.perecollet.mailagent.sync.application.service.SyncSettings;
import dev.perecollet.mailagent.sync.domain.ExtractionStatus;
import dev.perecollet.mailagent.sync.domain.FetchedAttachment;
import dev.perecollet.mailagent.sync.domain.FetchedMessage;
import dev.perecollet.mailagent.sync.domain.FlagState;
import dev.perecollet.mailagent.sync.domain.FolderRef;
import dev.perecollet.mailagent.sync.domain.FolderRole;
import dev.perecollet.mailagent.sync.domain.MailAccount;
import dev.perecollet.mailagent.sync.domain.MailboxStatus;
import jakarta.activation.DataHandler;
import jakarta.mail.Flags;
import jakarta.mail.Folder;
import jakarta.mail.Message;
import jakarta.mail.MessagingException;
import jakarta.mail.Part;
import jakarta.mail.Session;
import jakarta.mail.Store;
import jakarta.mail.UIDFolder;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeBodyPart;
import jakarta.mail.internet.MimeMessage;
import jakarta.mail.internet.MimeMultipart;
import jakarta.mail.util.ByteArrayDataSource;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.time.Duration;
import java.time.LocalDate;
import java.time.Period;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

class AngusMailServerReaderIT {

    @RegisterExtension
    static final GreenMailExtension GREEN_MAIL = new GreenMailExtension(ServerSetupTest.IMAP.dynamicPort());

    private static final String ADDRESS = "me@example.com";
    private static final String LOGIN = "me-login";
    private static final String PASSWORD = "invented-password";
    private static final FolderRef INBOX = new FolderRef("INBOX", FolderRole.INBOX);

    private final AngusMailServerReader reader = new AngusMailServerReader(
            new MimeParser(new PdfTextExtractor(), new SyncSettings(50, Period.ofMonths(6), 100_000, 10_000_000, Duration.ofDays(7), Duration.ofDays(30))),
            // GreenMail serves plain IMAP without STARTTLS
            ImapSettings.withoutStartTlsForTestsOnly(Duration.ofSeconds(10)));

    /** UIDs of the seeded plain text, HTML and PDF messages, as seen by an independent connection. */
    private List<Long> uids;

    @BeforeEach
    void seedMailbox() throws Exception {
        GreenMailUser user = GREEN_MAIL.setUser(ADDRESS, LOGIN, PASSWORD);

        MimeMessage plain = message("Plain subject");
        plain.setText("Invented plain body", "utf-8");
        plain.saveChanges();
        user.deliver(plain);

        MimeMessage html = message("HTML subject");
        html.setText("<p>Invented html body</p>", "utf-8", "html");
        html.saveChanges();
        user.deliver(html);

        MimeBodyPart text = new MimeBodyPart();
        text.setText("See the attached invoice", "utf-8");
        MimeBodyPart pdf = new MimeBodyPart();
        pdf.setDataHandler(new DataHandler(
                new ByteArrayDataSource(PdfFixtures.pdf("Invented invoice total"), "application/pdf")));
        pdf.setFileName("invoice.pdf");
        pdf.setDisposition(Part.ATTACHMENT);
        MimeMultipart mixed = new MimeMultipart("mixed");
        mixed.addBodyPart(text);
        mixed.addBodyPart(pdf);
        MimeMessage withPdf = message("PDF subject");
        withPdf.setContent(mixed);
        withPdf.saveChanges();
        user.deliver(withPdf);

        uids = inbox(snapshot()).stream().map(ServerMessage::uid).toList();
        assertThat(uids).hasSize(3);
    }

    @Test
    void aWrongPasswordFailsWithoutRevealingCredentials() {
        Throwable thrown = catchThrowable(() -> reader.open(account("wrong-invented-password")));

        assertThat(thrown).isInstanceOfSatisfying(MailServerException.class,
                failure -> assertThat(failure.reason()).isEqualTo(SyncFailureReason.AUTH));
        StringWriter stackTrace = new StringWriter();
        thrown.printStackTrace(new PrintWriter(stackTrace));
        assertThat(stackTrace.toString()).doesNotContain(LOGIN, "wrong-invented-password", PASSWORD);
    }

    @Test
    void productionSettingsRefuseAServerWithoutStartTls() {
        AngusMailServerReader productionReader =
                new AngusMailServerReader(mock(MimeParser.class), new ImapSettings(Duration.ofSeconds(10)));

        Throwable thrown = catchThrowable(() -> productionReader.open(account(PASSWORD)));

        // GreenMail's plain IMAP does not offer STARTTLS, so the connection fails before the login is sent
        assertThat(thrown).isInstanceOf(MailServerException.class);
    }

    @Test
    void resolvesExistingFoldersAndSkipsMissingOnes() throws Exception {
        onServer(store -> store.getFolder("Archive").create(Folder.HOLDS_MESSAGES));

        try (MailboxSession session = reader.open(account(PASSWORD))) {
            assertThat(session.resolveFolders(List.of("INBOX", "Missing", "Archive")))
                    .containsExactly(INBOX, new FolderRef("Archive", FolderRole.OTHER));
        }
    }

    @Test
    void reportsTheStatusOfAFolder() throws Exception {
        try (MailboxSession session = reader.open(account(PASSWORD))) {
            MailboxStatus status = session.status(INBOX);

            assertThat(status.uidValidity()).isPositive();
            assertThat(status.uidNext()).isEqualTo(uids.getLast() + 1);
            assertThat(status.messageCount()).isEqualTo(3);
        }
    }

    @Test
    void searchesUidsAfterACursor() {
        try (MailboxSession session = reader.open(account(PASSWORD))) {
            assertThat(session.uidsAfter(INBOX, 0)).containsExactlyElementsOf(uids);
            assertThat(session.uidsAfter(INBOX, uids.getFirst())).containsExactly(uids.get(1), uids.get(2));
            // "n:*" always matches the last message; nothing else may come back.
            assertThat(session.uidsAfter(INBOX, uids.getLast())).isSubsetOf(uids.getLast());
        }
    }

    @Test
    void searchesUidsByReceivedDate() {
        try (MailboxSession session = reader.open(account(PASSWORD))) {
            assertThat(session.uidsSince(INBOX, LocalDate.now().minusDays(1))).containsExactlyElementsOf(uids);
            assertThat(session.uidsSince(INBOX, LocalDate.now().plusDays(2))).isEmpty();
        }
    }

    @Test
    void fetchesBodiesHeadersAndAttachments() {
        try (MailboxSession session = reader.open(account(PASSWORD))) {
            List<FetchedMessage> messages = session.fetch(INBOX, uids);

            assertThat(messages).extracting(FetchedMessage::uid).containsExactlyElementsOf(uids);
            assertThat(messages)
                    .extracting(FetchedMessage::subject)
                    .containsExactly("Plain subject", "HTML subject", "PDF subject");
            assertThat(messages).allSatisfy(message -> {
                assertThat(message.fromAddress()).isEqualTo("sender@example.com");
                assertThat(message.toAddresses()).containsExactly(ADDRESS);
                assertThat(message.messageId()).isNotBlank();
                assertThat(message.seen()).isFalse();
            });
            assertThat(messages.get(0).plainText()).contains("Invented plain body");
            assertThat(messages.get(1).html()).contains("<p>Invented html body</p>");
            assertThat(messages.get(2).plainText()).contains("See the attached invoice");
            assertThat(messages.get(2).attachments()).singleElement().satisfies(attachment -> {
                assertThat(attachment.fileName()).isEqualTo("invoice.pdf");
                assertThat(attachment.partPath()).isEqualTo("2");
                assertThat(attachment.extractionStatus()).isEqualTo(ExtractionStatus.DONE);
                assertThat(attachment.extractedText()).contains("Invented invoice total");
            });
            assertThat(messages.get(0).attachments()).extracting(FetchedAttachment::partPath).isEmpty();
        }
    }

    @Test
    void flagsReflectWhatAnotherClientSetAndLeaveTheServerUnchanged() throws Exception {
        onServer(store -> {
            Folder inbox = store.getFolder("INBOX");
            inbox.open(Folder.READ_WRITE);
            inbox.getMessage(2).setFlag(Flags.Flag.SEEN, true);
            inbox.close(false);
        });
        Map<String, List<ServerMessage>> before = snapshot();
        assertThat(inbox(before).get(1).flags()).contains("SEEN");

        // A new session: Angus caches the flags it has already read within a session.
        try (MailboxSession session = reader.open(account(PASSWORD))) {
            assertThat(session.flags(INBOX, List.of(uids.get(0), uids.get(1), uids.get(2), uids.getLast() + 100)))
                    .containsExactlyInAnyOrder(
                            new FlagState(uids.get(0), false),
                            new FlagState(uids.get(1), true),
                            new FlagState(uids.get(2), false));
            assertThat(session.flags(INBOX, List.of())).isEmpty();
        }

        assertThat(snapshot()).isEqualTo(before);
    }

    @Test
    void aNewSessionSeesAFlagThatChangedBackToUnseen() throws Exception {
        onServer(store -> {
            Folder inbox = store.getFolder("INBOX");
            inbox.open(Folder.READ_WRITE);
            inbox.getMessage(1).setFlag(Flags.Flag.SEEN, true);
            inbox.close(false);
        });
        try (MailboxSession session = reader.open(account(PASSWORD))) {
            assertThat(session.flags(INBOX, List.of(uids.get(0)))).containsExactly(new FlagState(uids.get(0), true));
        }
        onServer(store -> {
            Folder inbox = store.getFolder("INBOX");
            inbox.open(Folder.READ_WRITE);
            inbox.getMessage(1).setFlag(Flags.Flag.SEEN, false);
            inbox.close(false);
        });

        try (MailboxSession session = reader.open(account(PASSWORD))) {
            assertThat(session.flags(INBOX, List.of(uids.get(0)))).containsExactly(new FlagState(uids.get(0), false));
        }
    }

    @Test
    void allUidsListsTheFolderAndDropsAMessageExpungedByAnotherClient() throws Exception {
        try (MailboxSession session = reader.open(account(PASSWORD))) {
            assertThat(session.allUids(INBOX)).containsExactlyElementsOf(uids);
        }
        onServer(store -> {
            Folder inbox = store.getFolder("INBOX");
            inbox.open(Folder.READ_WRITE);
            inbox.getMessage(2).setFlag(Flags.Flag.DELETED, true);
            inbox.close(true);
        });
        Map<String, List<ServerMessage>> before = snapshot();
        assertThat(inbox(before)).hasSize(2);

        try (MailboxSession session = reader.open(account(PASSWORD))) {
            assertThat(session.allUids(INBOX)).containsExactly(uids.get(0), uids.get(2));
        }

        assertThat(snapshot()).isEqualTo(before);
    }

    @Test
    void allUidsOfAnEmptyFolderIsEmpty() throws Exception {
        onServer(store -> store.getFolder("Archive").create(Folder.HOLDS_MESSAGES));

        try (MailboxSession session = reader.open(account(PASSWORD))) {
            assertThat(session.allUids(new FolderRef("Archive", FolderRole.OTHER))).isEmpty();
        }
    }

    @Test
    void skipsUidsThatAreNotOnTheServer() {
        try (MailboxSession session = reader.open(account(PASSWORD))) {
            assertThat(session.fetch(INBOX, List.of(uids.getFirst(), uids.getLast() + 100)))
                    .extracting(FetchedMessage::uid)
                    .containsExactly(uids.getFirst());
            assertThat(session.fetch(INBOX, List.of())).isEmpty();
        }
    }

    @Test
    void aWholeCycleLeavesTheServerUnchanged() throws Exception {
        onServer(store -> store.getFolder("Archive").create(Folder.HOLDS_MESSAGES));
        // Flags already set must survive too, not only stay unset.
        onServer(store -> {
            Folder inbox = store.getFolder("INBOX");
            inbox.open(Folder.READ_WRITE);
            inbox.getMessage(2).setFlag(Flags.Flag.FLAGGED, true);
            inbox.getMessage(2).setFlags(new Flags("invented-label"), true);
            inbox.close(false);
        });
        Map<String, List<ServerMessage>> before = snapshot();
        assertThat(before).containsKeys("INBOX", "Archive");
        assertThat(inbox(before).get(1).flags()).containsExactlyInAnyOrder("FLAGGED", "invented-label");

        try (MailboxSession session = reader.open(account(PASSWORD))) {
            for (FolderRef folder : session.resolveFolders(List.of("INBOX", "Archive", "Missing", "\\Sent"))) {
                session.status(folder);
                session.uidsSince(folder, LocalDate.now().minusDays(1));
                session.fetch(folder, session.uidsAfter(folder, 0));
            }
        }

        Map<String, List<ServerMessage>> after = snapshot();
        assertThat(after).isEqualTo(before);
        assertThat(inbox(after)).hasSize(3);
    }

    /** Control for the test above: this server does record a non-peeking read, and the snapshot sees it. */
    @Test
    void theSnapshotDetectsAMessageReadWithoutPeeking() throws Exception {
        onServer(store -> {
            Folder inbox = store.getFolder("INBOX");
            inbox.open(Folder.READ_WRITE);
            try {
                inbox.getMessage(1).getContent();
            } catch (java.io.IOException e) {
                throw new MessagingException("read failed", e);
            }
            inbox.close(false);
        });

        assertThat(inbox(snapshot()).getFirst().flags()).contains("SEEN");
    }

    @Test
    void closeIsIdempotent() {
        MailboxSession session = reader.open(account(PASSWORD));
        session.status(INBOX);

        assertThatCode(() -> {
                    session.close();
                    session.close();
                })
                .doesNotThrowAnyException();
    }

    private static MailAccount account(String password) {
        return new MailAccount(
                "test",
                "127.0.0.1",
                GREEN_MAIL.getImap().getPort(),
                false,
                LOGIN,
                password,
                List.of(ADDRESS),
                List.of("INBOX"));
    }

    private static MimeMessage message(String subject) throws MessagingException {
        MimeMessage message = new MimeMessage(Session.getInstance(new Properties()));
        message.setFrom(new InternetAddress("sender@example.com"));
        message.setRecipient(Message.RecipientType.TO, new InternetAddress(ADDRESS));
        message.setSubject(subject);
        return message;
    }

    /** RECENT is left out: the server changes it on its own whenever a session selects the folder. */
    private static final Map<Flags.Flag, String> SYSTEM_FLAGS = Map.of(
            Flags.Flag.SEEN, "SEEN",
            Flags.Flag.DELETED, "DELETED",
            Flags.Flag.FLAGGED, "FLAGGED",
            Flags.Flag.ANSWERED, "ANSWERED",
            Flags.Flag.DRAFT, "DRAFT");

    private record ServerMessage(long uid, Set<String> flags) {}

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

    /** Every folder on the server with its messages and their flags. */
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
                    Flags flags = message.getFlags();
                    Set<String> names = new TreeSet<>(List.of(flags.getUserFlags()));
                    SYSTEM_FLAGS.forEach((flag, name) -> {
                        if (flags.contains(flag)) {
                            names.add(name);
                        }
                    });
                    messages.add(new ServerMessage(((UIDFolder) folder).getUID(message), names));
                }
                folder.close(false);
            }
        });
        return folders;
    }

    private static List<ServerMessage> inbox(Map<String, List<ServerMessage>> snapshot) {
        return snapshot.get("INBOX");
    }
}
