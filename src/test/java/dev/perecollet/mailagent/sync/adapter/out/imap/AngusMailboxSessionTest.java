package dev.perecollet.mailagent.sync.adapter.out.imap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import dev.perecollet.mailagent.sync.application.port.out.MailServerException;
import dev.perecollet.mailagent.sync.domain.FetchedMessage;
import dev.perecollet.mailagent.sync.domain.FlagState;
import dev.perecollet.mailagent.sync.domain.FolderRef;
import dev.perecollet.mailagent.sync.domain.FolderRole;
import dev.perecollet.mailagent.sync.domain.SyncFailureReason;
import jakarta.mail.FetchProfile;
import jakarta.mail.Flags;
import jakarta.mail.Folder;
import jakarta.mail.FolderClosedException;
import jakarta.mail.Message;
import jakarta.mail.MessageRemovedException;
import jakarta.mail.MessagingException;
import jakarta.mail.StoreClosedException;
import jakarta.mail.UIDFolder;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.net.SocketTimeoutException;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import org.eclipse.angus.mail.iap.CommandFailedException;
import org.eclipse.angus.mail.imap.IMAPFolder;
import org.eclipse.angus.mail.imap.IMAPMessage;
import org.eclipse.angus.mail.imap.IMAPStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

/** What GreenMail cannot show: special-use attributes, expunges during a read and server errors. */
@ExtendWith(MockitoExtension.class)
class AngusMailboxSessionTest {

    private static final FolderRef INBOX = new FolderRef("INBOX", FolderRole.INBOX);

    /** Stands for mailbox content the server may echo in an error. */
    private static final String MARKER = "secret-marker-from-the-mailbox";

    @Mock
    private IMAPStore store;

    @Mock
    private MimeParser parser;

    @Mock
    private IMAPFolder root;

    private IMAPFolder inbox;
    private IMAPFolder sent;
    private AngusMailboxSession session;

    @BeforeEach
    void setUp() throws MessagingException {
        inbox = folder("INBOX");
        sent = folder("[Mail]/Enviados", "\\HasNoChildren", "\\Sent");
        IMAPFolder missing = mock(IMAPFolder.class);
        lenient().when(store.getFolder(anyString())).thenReturn(missing);
        lenient().when(store.getFolder("INBOX")).thenReturn(inbox);
        lenient().when(store.getFolder("[Mail]/Enviados")).thenReturn(sent);
        lenient().when(store.getDefaultFolder()).thenReturn(root);
        lenient().when(root.list(anyString())).thenReturn(new Folder[] {inbox, sent});
        session = new AngusMailboxSession("test", store, parser);
    }

    @Test
    void resolvesTheSentAttributeToTheRealFolderName() {
        assertThat(session.resolveFolders(List.of("INBOX", "\\Sent")))
                .containsExactly(INBOX, new FolderRef("[Mail]/Enviados", FolderRole.SENT));
    }

    @Test
    void aFolderConfiguredByNameWithTheSentAttributeHasTheSentRole() {
        assertThat(session.resolveFolders(List.of("[Mail]/Enviados")))
                .containsExactly(new FolderRef("[Mail]/Enviados", FolderRole.SENT));
    }

    @Test
    void returnsEachFolderOnce() {
        assertThat(session.resolveFolders(List.of("\\Sent", "[Mail]/Enviados", "INBOX", "INBOX")))
                .containsExactly(new FolderRef("[Mail]/Enviados", FolderRole.SENT), INBOX);
    }

    @Test
    void skipsASpecialUseAttributeNoFolderHas() {
        assertThat(session.resolveFolders(List.of("\\Junk", "INBOX"))).containsExactly(INBOX);
    }

    @Test
    void folderNamesListsEveryFolderOnTheServerByFullName() throws MessagingException {
        assertThat(session.folderNames()).containsExactly("INBOX", "[Mail]/Enviados");
        verify(root).list("*");
    }

    @Test
    void aServerErrorWhileListingFoldersBecomesAMailServerException() throws MessagingException {
        lenient().when(root.list(anyString())).thenThrow(new MessagingException("NO invented failure"));

        assertThatThrownBy(() -> session.folderNames()).isInstanceOf(MailServerException.class);
    }

    @Test
    void aServerErrorIsClassifiedFromTheLibraryException() throws MessagingException {
        lenient().when(root.list(anyString()))
                .thenThrow(new MessagingException("NO", new SocketTimeoutException(MARKER)));

        assertThatThrownBy(() -> session.folderNames())
                .isInstanceOfSatisfying(MailServerException.class,
                        failure -> assertThat(failure.reason()).isEqualTo(SyncFailureReason.TIMEOUT));
    }

    @Test
    void aClosedFolderIsAConnectionFailure() throws MessagingException {
        lenient().doThrow(new FolderClosedException(null)).when(inbox).open(anyInt());
        lenient().when(inbox.getUIDValidity()).thenThrow(new FolderClosedException(null));

        assertThatThrownBy(() -> session.status(INBOX))
                .isInstanceOfSatisfying(MailServerException.class,
                        failure -> assertThat(failure.reason()).isEqualTo(SyncFailureReason.CONNECTION));
    }

    @Test
    void anUnclassifiedFailureIsOther() throws MessagingException {
        lenient().when(root.list(anyString())).thenThrow(new IllegalStateException(MARKER));

        assertThatThrownBy(() -> session.folderNames())
                .isInstanceOfSatisfying(MailServerException.class,
                        failure -> assertThat(failure.reason()).isEqualTo(SyncFailureReason.OTHER));
    }

    @Test
    void aParserFailureIsClassifiedFromItsLibraryCause() throws MessagingException {
        IMAPMessage message = message(1);
        lenient().when(inbox.getMessagesByUID(any(long[].class))).thenReturn(new Message[] {message});
        lenient().when(parser.parse(1, message))
                .thenThrow(new MailServerException("failed", new StoreClosedException(null)));

        assertThatThrownBy(() -> session.fetch(INBOX, List.of(1L)))
                .isInstanceOfSatisfying(MailServerException.class,
                        failure -> assertThat(failure.reason()).isEqualTo(SyncFailureReason.CONNECTION));
    }

    @Test
    void aMissingUidNextIsNull() throws MessagingException {
        lenient().when(inbox.getUIDValidity()).thenReturn(100L);
        lenient().when(inbox.getUIDNext()).thenReturn(-1L);

        assertThat(session.status(INBOX).uidNext()).isNull();
    }

    @Test
    void aServerErrorOnStatusBecomesAMailServerException() throws MessagingException {
        MessagingException failure = new MessagingException("NO invented failure");
        lenient().doThrow(failure).when(inbox).open(anyInt());
        lenient().when(inbox.getUIDValidity()).thenThrow(failure);
        lenient().when(inbox.getMessageCount()).thenThrow(failure);

        assertThatThrownBy(() -> session.status(INBOX)).isInstanceOf(MailServerException.class);
    }

    @Test
    void opensFoldersReadOnly() throws MessagingException {
        IMAPMessage message = message(1);
        lenient().when(parser.parse(anyLong(), any())).thenReturn(parsed(1));
        lenient().when(inbox.getMessagesByUID(any(long[].class))).thenReturn(new Message[] {message});

        session.fetch(INBOX, List.of(1L));

        verify(inbox, atLeastOnce()).open(Folder.READ_ONLY);
        verify(inbox, never()).open(Folder.READ_WRITE);
    }

    @Test
    void closesFoldersWithoutExpunging() throws MessagingException {
        lenient().when(inbox.getMessagesByUID(any(long[].class))).thenReturn(new Message[0]);
        lenient().when(inbox.isOpen()).thenReturn(true);
        session.fetch(INBOX, List.of(1L));

        session.close();

        verify(inbox).close(false);
        verify(inbox, never()).close(true);
    }

    @Test
    void prefetchesWithoutDownloadingWholeMessages() throws MessagingException {
        IMAPMessage message = message(1);
        lenient().when(inbox.getMessagesByUID(any(long[].class))).thenReturn(new Message[] {message});
        lenient().when(parser.parse(anyLong(), any())).thenReturn(parsed(1));

        session.fetch(INBOX, List.of(1L));

        ArgumentCaptor<FetchProfile> profile = ArgumentCaptor.forClass(FetchProfile.class);
        verify(inbox, atLeastOnce()).fetch(any(), profile.capture());
        assertThat(profile.getAllValues()).allSatisfy(captured ->
                assertThat(captured.contains(IMAPFolder.FetchProfileItem.MESSAGE)).isFalse());
    }

    @Test
    void skipsAMessageExpungedWhileItWasBeingParsed() throws MessagingException {
        AtomicBoolean expunged = new AtomicBoolean();
        IMAPMessage gone = message(1);
        IMAPMessage kept = message(2);
        lenient().when(gone.isExpunged()).thenAnswer(call -> expunged.get());
        lenient().when(inbox.getMessagesByUID(any(long[].class))).thenReturn(new Message[] {gone, kept});
        lenient().when(parser.parse(1, gone)).thenAnswer(call -> {
            expunged.set(true);
            return parsed(1);
        });
        lenient().when(parser.parse(2, kept)).thenReturn(parsed(2));

        assertThat(session.fetch(INBOX, List.of(1L, 2L))).extracting(FetchedMessage::uid).containsExactly(2L);
    }

    @Test
    void skipsAMessageRemovedDuringTheRead() throws MessagingException {
        IMAPMessage gone = message(1);
        IMAPMessage kept = message(2);
        lenient().when(inbox.getMessagesByUID(any(long[].class))).thenReturn(new Message[] {gone, kept});
        lenient().when(parser.parse(1, gone))
                .thenThrow(new MailServerException("failed", new MessageRemovedException()));
        lenient().when(parser.parse(2, kept)).thenReturn(parsed(2));

        assertThat(session.fetch(INBOX, List.of(1L, 2L))).extracting(FetchedMessage::uid).containsExactly(2L);
    }

    @Test
    void otherServerFailuresDuringAReadAreNotSwallowed() throws MessagingException {
        IMAPMessage message = message(1);
        lenient().when(inbox.getMessagesByUID(any(long[].class))).thenReturn(new Message[] {message});
        lenient().when(parser.parse(1, message))
                .thenThrow(new MailServerException("failed", new MessagingException("connection lost")));

        assertThatThrownBy(() -> session.fetch(INBOX, List.of(1L))).isInstanceOf(MailServerException.class);
    }

    @Test
    void flagsAreReadWithoutTheMessageContent() throws MessagingException {
        IMAPMessage seen = message(1);
        IMAPMessage unseen = message(2);
        lenient().when(seen.isSet(Flags.Flag.SEEN)).thenReturn(true);
        lenient().when(unseen.isSet(Flags.Flag.SEEN)).thenReturn(false);
        lenient().when(inbox.getMessagesByUID(any(long[].class))).thenReturn(new Message[] {seen, unseen});

        List<FlagState> flags = session.flags(INBOX, List.of(1L, 2L));

        assertThat(flags).containsExactlyInAnyOrder(new FlagState(1, true), new FlagState(2, false));
        ArgumentCaptor<FetchProfile> profile = ArgumentCaptor.forClass(FetchProfile.class);
        verify(inbox, atLeastOnce()).fetch(any(), profile.capture());
        assertThat(profile.getAllValues()).allSatisfy(captured -> {
            assertThat(captured.contains(FetchProfile.Item.FLAGS)).isTrue();
            assertThat(captured.contains(IMAPFolder.FetchProfileItem.MESSAGE)).isFalse();
            assertThat(captured.contains(FetchProfile.Item.CONTENT_INFO)).isFalse();
            assertThat(captured.contains(FetchProfile.Item.ENVELOPE)).isFalse();
        });
        verify(inbox, atLeastOnce()).open(Folder.READ_ONLY);
        verify(inbox, never()).open(Folder.READ_WRITE);
    }

    @Test
    void readingFlagsNeverWritesAnything() throws MessagingException {
        IMAPMessage message = message(1);
        lenient().when(message.isSet(Flags.Flag.SEEN)).thenReturn(true);
        lenient().when(inbox.getMessagesByUID(any(long[].class))).thenReturn(new Message[] {message});

        session.flags(INBOX, List.of(1L));

        verify(message, never()).setFlag(any(), anyBoolean());
        verify(message, never()).setFlags(any(), anyBoolean());
        verify(inbox, never()).setFlags(any(Message[].class), any(), anyBoolean());
        verify(inbox, never()).expunge();
    }

    @Test
    void flagsOmitUidsThatAreGoneOrBeingExpunged() throws MessagingException {
        IMAPMessage kept = message(1);
        IMAPMessage expunged = message(3);
        lenient().when(expunged.isExpunged()).thenReturn(true);
        // The server returns no message (null) for UID 2.
        lenient().when(inbox.getMessagesByUID(any(long[].class))).thenReturn(new Message[] {kept, null, expunged});

        assertThat(session.flags(INBOX, List.of(1L, 2L, 3L))).containsExactly(new FlagState(1, false));
    }

    @Test
    void anEmptyUidListDoesNotTouchTheServer() throws MessagingException {
        assertThat(session.flags(INBOX, List.of())).isEmpty();

        verify(inbox, never()).open(anyInt());
    }

    @Test
    void aServerErrorWhileReadingFlagsBecomesAMailServerException() throws MessagingException {
        lenient().doThrow(new MessagingException("NO invented failure")).when(inbox).open(anyInt());

        assertThatThrownBy(() -> session.flags(INBOX, List.of(1L))).isInstanceOf(MailServerException.class);
    }

    @Test
    void listsEveryUidReadingOnlyUids() throws MessagingException {
        IMAPMessage first = message(4);
        IMAPMessage second = message(9);
        stubAllMessages(first, second);

        assertThat(session.allUids(INBOX)).containsExactlyInAnyOrder(4L, 9L);

        ArgumentCaptor<FetchProfile> profile = ArgumentCaptor.forClass(FetchProfile.class);
        verify(inbox, atLeastOnce()).fetch(any(), profile.capture());
        assertThat(profile.getAllValues()).allSatisfy(captured -> {
            assertThat(captured.contains(UIDFolder.FetchProfileItem.UID)).isTrue();
            assertThat(captured.contains(FetchProfile.Item.FLAGS)).isFalse();
            assertThat(captured.contains(FetchProfile.Item.ENVELOPE)).isFalse();
            assertThat(captured.contains(FetchProfile.Item.CONTENT_INFO)).isFalse();
            assertThat(captured.contains(IMAPFolder.FetchProfileItem.MESSAGE)).isFalse();
        });
        verify(inbox, atLeastOnce()).open(Folder.READ_ONLY);
        verify(inbox, never()).open(Folder.READ_WRITE);
        verify(inbox, never()).expunge();
    }

    @Test
    void anEmptyFolderHasNoUids() throws MessagingException {
        stubAllMessages();

        assertThat(session.allUids(INBOX)).isEmpty();
    }

    @Test
    void allUidsSkipsMessagesBeingExpunged() throws MessagingException {
        IMAPMessage kept = message(1);
        IMAPMessage expunged = message(2);
        lenient().when(expunged.isExpunged()).thenReturn(true);
        stubAllMessages(kept, expunged);

        assertThat(session.allUids(INBOX)).containsExactly(1L);
    }

    @Test
    void aServerErrorListingUidsBecomesAMailServerException() throws MessagingException {
        lenient().doThrow(new MessagingException("NO invented failure")).when(inbox).open(anyInt());

        assertThatThrownBy(() -> session.allUids(INBOX)).isInstanceOf(MailServerException.class);
    }

    @Test
    void aServerErrorKeepsNoLibraryMessageInTheLoggedStackTrace() throws MessagingException {
        CommandFailedException response = new CommandFailedException("NO [AUTHORIZATIONFAILED] " + MARKER);
        MessagingException failure = new MessagingException("SEARCH failed: " + MARKER, response);
        lenient().doThrow(failure).when(inbox).open(anyInt());

        MailServerException thrown = catchMailServerException(() -> session.allUids(INBOX));

        assertThat(stackTrace(thrown))
                .doesNotContain(MARKER)
                .contains("list all UIDs", "account test", "folder INBOX")
                .contains("MessagingException", "CommandFailedException", "[AUTHORIZATIONFAILED]");
        assertThat(thrown.getCause()).isNull();
    }

    @Test
    void aFailureReadingAMessageKeepsNoLibraryMessageInTheLoggedStackTrace() throws MessagingException {
        IMAPMessage message = message(1);
        lenient().when(inbox.getMessagesByUID(any(long[].class))).thenReturn(new Message[] {message});
        lenient().when(parser.parse(1, message))
                .thenThrow(new MailServerException("Failed to read message uid 1 from the server",
                        new MessagingException(MARKER)));

        MailServerException thrown = catchMailServerException(() -> session.fetch(INBOX, List.of(1L)));

        assertThat(stackTrace(thrown))
                .doesNotContain(MARKER)
                .contains("fetch", "account test", "folder INBOX", "uid 1", "MessagingException");
        assertThat(thrown.getCause()).isNull();
    }

    @Test
    void aRuntimeFailureKeepsNoLibraryMessageInTheLoggedStackTrace() throws MessagingException {
        lenient().when(root.list(anyString())).thenThrow(new IllegalStateException(MARKER));

        MailServerException thrown = catchMailServerException(() -> session.folderNames());

        assertThat(stackTrace(thrown))
                .doesNotContain(MARKER)
                .contains("list folders", "account test", "IllegalStateException");
    }

    private static MailServerException catchMailServerException(Runnable call) {
        try {
            call.run();
        } catch (MailServerException e) {
            return e;
        }
        throw new AssertionError("expected a MailServerException");
    }

    private static String stackTrace(Throwable thrown) {
        StringWriter out = new StringWriter();
        thrown.printStackTrace(new PrintWriter(out));
        return out.toString();
    }

    /** Whichever way the adapter enumerates the folder, it gets these messages. */
    private void stubAllMessages(Message... messages) throws MessagingException {
        lenient().when(inbox.getMessages()).thenReturn(messages);
        lenient().when(inbox.getMessagesByUID(anyLong(), anyLong())).thenReturn(messages);
        lenient().when(inbox.getMessageCount()).thenReturn(messages.length);
    }

    private static IMAPFolder folder(String fullName, String... attributes) throws MessagingException {
        IMAPFolder folder = mock(IMAPFolder.class);
        lenient().when(folder.getFullName()).thenReturn(fullName);
        lenient().when(folder.getName()).thenReturn(fullName.substring(fullName.lastIndexOf('/') + 1));
        lenient().when(folder.exists()).thenReturn(true);
        lenient().when(folder.getType()).thenReturn(Folder.HOLDS_MESSAGES);
        lenient().when(folder.getAttributes()).thenReturn(attributes);
        return folder;
    }

    private IMAPMessage message(long uid) throws MessagingException {
        IMAPMessage message = mock(IMAPMessage.class);
        lenient().when(inbox.getUID(message)).thenReturn(uid);
        lenient().when(inbox.getMessageByUID(uid)).thenReturn(message);
        return message;
    }

    private static FetchedMessage parsed(long uid) {
        return new FetchedMessage(
                uid, Instant.EPOCH, null, null, null, null, null, null, List.of(), List.of(), null, false, false,
                false, null, null, List.of());
    }
}
