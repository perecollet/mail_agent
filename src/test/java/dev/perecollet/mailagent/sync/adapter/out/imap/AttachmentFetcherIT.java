package dev.perecollet.mailagent.sync.adapter.out.imap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.Mockito.mock;

import com.icegreen.greenmail.junit5.GreenMailExtension;
import com.icegreen.greenmail.user.GreenMailUser;
import com.icegreen.greenmail.util.ServerSetupTest;
import dev.perecollet.mailagent.sync.domain.MailAccount;
import dev.perecollet.mailagent.sync.domain.MailAccounts;
import dev.perecollet.mailagent.telegram.application.port.out.AttachmentDownloadException;
import dev.perecollet.mailagent.telegram.application.port.out.AttachmentDownloader.Downloaded;
import dev.perecollet.mailagent.telegram.application.port.out.AttachmentDownloader.Gone;
import dev.perecollet.mailagent.telegram.application.port.out.AttachmentDownloader.Result;
import dev.perecollet.mailagent.telegram.application.port.out.AttachmentDownloader.Source;
import dev.perecollet.mailagent.telegram.application.port.out.AttachmentDownloader.TooLarge;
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
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

/**
 * {@link AttachmentFetcher} against GreenMail: the right bytes for each part path, "gone" for anything that no longer
 * names the attachment, and the server left exactly as it was (no {@code \Seen}, nothing moved or deleted).
 */
class AttachmentFetcherIT {

    @RegisterExtension
    static final GreenMailExtension GREEN_MAIL = new GreenMailExtension(ServerSetupTest.IMAP.dynamicPort());

    private static final String ADDRESS = "me@example.com";
    private static final String LOGIN = "me-login";
    private static final String PASSWORD = "invented-password";
    private static final int MAX = 1_000_000;

    private static final byte[] PDF = "%PDF-1.4 invented invoice bytes".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] NESTED = new byte[] {0, 1, 2, (byte) 0xFF, 10, 13, 42};
    private static final byte[] SINGLE = "invented single-part payload".getBytes(StandardCharsets.UTF_8);

    private final AngusMailServerReader reader = new AngusMailServerReader(
            mock(MimeParser.class), ImapSettings.withoutStartTlsForTestsOnly(Duration.ofSeconds(10)));

    private long uidValidity;
    private long mixedUid;
    private long singleUid;

    @BeforeEach
    void seedMailbox() throws Exception {
        GreenMailUser user = GREEN_MAIL.setUser(ADDRESS, LOGIN, PASSWORD);

        // 1 text, 2 invoice.pdf, 3 multipart/mixed (3.1 text, 3.2 data.bin)
        MimeMultipart inner = new MimeMultipart("mixed");
        inner.addBodyPart(text("Inner invented text"));
        inner.addBodyPart(attachment(NESTED, "application/octet-stream", "data.bin"));
        MimeBodyPart innerPart = new MimeBodyPart();
        innerPart.setContent(inner);
        MimeMultipart mixed = new MimeMultipart("mixed");
        mixed.addBodyPart(text("See the attached invoice"));
        mixed.addBodyPart(attachment(PDF, "application/pdf", "invoice.pdf"));
        mixed.addBodyPart(innerPart);
        MimeMessage withAttachments = message("With attachments");
        withAttachments.setContent(mixed);
        withAttachments.saveChanges();
        user.deliver(withAttachments);

        MimeMessage single = message("Single part");
        single.setDataHandler(new DataHandler(new ByteArrayDataSource(SINGLE, "application/octet-stream")));
        single.setFileName("single.bin");
        single.setDisposition(Part.ATTACHMENT);
        single.saveChanges();
        user.deliver(single);

        onServer(store -> {
            Folder inbox = store.getFolder("INBOX");
            inbox.open(Folder.READ_ONLY);
            UIDFolder uidFolder = (UIDFolder) inbox;
            uidValidity = uidFolder.getUIDValidity();
            mixedUid = uidFolder.getUID(inbox.getMessage(1));
            singleUid = uidFolder.getUID(inbox.getMessage(2));
            inbox.close(false);
        });
    }

    private AttachmentFetcher fetcher(String password) {
        return new AttachmentFetcher(reader, new MailAccounts(List.of(account(password))));
    }

    private Result download(String folder, long validity, long uid, String path, int maxBytes) {
        return fetcher(PASSWORD).download(new Source("test", folder, validity, uid, path), maxBytes);
    }

    @Test
    void downloadsTheDecodedPartWithoutChangingTheServer() throws Exception {
        List<String> before = snapshot();

        Result result = download("INBOX", uidValidity, mixedUid, "2", MAX);

        assertThat(result).isInstanceOf(Downloaded.class);
        assertThat(((Downloaded) result).content()).isEqualTo(PDF);
        assertThat(snapshot()).isEqualTo(before).noneMatch(message -> message.contains("SEEN"));
    }

    @Test
    void downloadsANestedPart() {
        Result result = download("INBOX", uidValidity, mixedUid, "3.2", MAX);

        assertThat(((Downloaded) result).content()).isEqualTo(NESTED);
    }

    @Test
    void downloadsTheBodyOfASinglePartMessageAsPartOne() throws Exception {
        List<String> before = snapshot();

        Result result = download("INBOX", uidValidity, singleUid, "1", MAX);

        assertThat(((Downloaded) result).content()).isEqualTo(SINGLE);
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test
    void aPartLargerThanTheLimitIsTooLarge() {
        assertThat(download("INBOX", uidValidity, mixedUid, "2", PDF.length - 1)).isInstanceOf(TooLarge.class);
        assertThat(download("INBOX", uidValidity, mixedUid, "2", PDF.length)).isInstanceOf(Downloaded.class);
    }

    @Test
    void anythingThatNoLongerNamesTheAttachmentIsGone() throws Exception {
        List<String> before = snapshot();

        assertThat(download("INBOX", uidValidity + 1, mixedUid, "2", MAX)).as("UIDVALIDITY changed")
                .isInstanceOf(Gone.class);
        assertThat(download("INBOX", uidValidity, singleUid + 100, "2", MAX)).as("message deleted")
                .isInstanceOf(Gone.class);
        assertThat(download("INBOX", uidValidity, mixedUid, "9", MAX)).as("no such part")
                .isInstanceOf(Gone.class);
        assertThat(download("INBOX", uidValidity, mixedUid, "2.1", MAX)).as("below a leaf part")
                .isInstanceOf(Gone.class);
        assertThat(download("INBOX", uidValidity, singleUid, "2", MAX)).as("single part has only part 1")
                .isInstanceOf(Gone.class);
        assertThat(download("Missing", uidValidity, mixedUid, "2", MAX)).as("folder deleted")
                .isInstanceOf(Gone.class);
        assertThat(fetcher(PASSWORD).download(new Source("removed", "INBOX", uidValidity, mixedUid, "2"), MAX))
                .as("account no longer configured").isInstanceOf(Gone.class);
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test
    void aServerFailureIsReportedWithoutCredentials() {
        Throwable thrown = catchThrowable(() -> fetcher("wrong-invented-password")
                .download(new Source("test", "INBOX", uidValidity, mixedUid, "2"), MAX));

        assertThat(thrown).isInstanceOf(AttachmentDownloadException.class).hasNoCause();
        StringWriter stackTrace = new StringWriter();
        thrown.printStackTrace(new PrintWriter(stackTrace));
        assertThat(stackTrace.toString()).doesNotContain(LOGIN, PASSWORD, "wrong-invented-password");
    }

    private static MailAccount account(String password) {
        return new MailAccount("test", "127.0.0.1", GREEN_MAIL.getImap().getPort(), false, LOGIN, password,
                List.of(ADDRESS), List.of("INBOX"));
    }

    private static MimeMessage message(String subject) throws MessagingException {
        MimeMessage message = new MimeMessage(Session.getInstance(new Properties()));
        message.setFrom(new InternetAddress("sender@example.com"));
        message.setRecipient(Message.RecipientType.TO, new InternetAddress(ADDRESS));
        message.setSubject(subject);
        return message;
    }

    private static MimeBodyPart text(String text) throws MessagingException {
        MimeBodyPart part = new MimeBodyPart();
        part.setText(text, "utf-8");
        return part;
    }

    private static MimeBodyPart attachment(byte[] content, String type, String name) throws MessagingException {
        MimeBodyPart part = new MimeBodyPart();
        part.setDataHandler(new DataHandler(new ByteArrayDataSource(content, type)));
        part.setFileName(name);
        part.setDisposition(Part.ATTACHMENT);
        return part;
    }

    private static final Map<Flags.Flag, String> SYSTEM_FLAGS = new LinkedHashMap<>(Map.of(
            Flags.Flag.SEEN, "SEEN",
            Flags.Flag.DELETED, "DELETED",
            Flags.Flag.FLAGGED, "FLAGGED",
            Flags.Flag.ANSWERED, "ANSWERED",
            Flags.Flag.DRAFT, "DRAFT"));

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

    /** Every folder, message UID and system flag on the server (RECENT left out: the server changes it). */
    private static List<String> snapshot() throws MessagingException {
        List<String> state = new ArrayList<>();
        onServer(store -> {
            for (Folder folder : store.getDefaultFolder().list("*")) {
                if ((folder.getType() & Folder.HOLDS_MESSAGES) == 0) {
                    state.add(folder.getFullName());
                    continue;
                }
                folder.open(Folder.READ_ONLY);
                for (Message message : folder.getMessages()) {
                    Flags flags = message.getFlags();
                    StringBuilder line = new StringBuilder(folder.getFullName()).append('/')
                            .append(((UIDFolder) folder).getUID(message));
                    SYSTEM_FLAGS.forEach((flag, name) -> {
                        if (flags.contains(flag)) {
                            line.append(' ').append(name);
                        }
                    });
                    state.add(line.toString());
                }
                folder.close(false);
            }
        });
        return state;
    }
}
