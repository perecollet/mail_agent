package dev.perecollet.mailagent.sync.adapter.out.imap;

import dev.perecollet.mailagent.sync.application.port.out.MailServerException;
import dev.perecollet.mailagent.sync.application.port.out.MailboxSession;
import dev.perecollet.mailagent.sync.domain.FetchedMessage;
import dev.perecollet.mailagent.sync.domain.FlagState;
import dev.perecollet.mailagent.sync.domain.FolderRef;
import dev.perecollet.mailagent.sync.domain.FolderRole;
import dev.perecollet.mailagent.sync.domain.MailboxStatus;
import dev.perecollet.mailagent.sync.domain.SyncFailureReason;
import jakarta.mail.FetchProfile;
import jakarta.mail.Flags;
import jakarta.mail.Folder;
import jakarta.mail.FolderNotFoundException;
import jakarta.mail.Message;
import jakarta.mail.MessageRemovedException;
import jakarta.mail.MessagingException;
import jakarta.mail.Multipart;
import jakarta.mail.Part;
import jakarta.mail.Store;
import jakarta.mail.UIDFolder;
import jakarta.mail.search.ComparisonTerm;
import jakarta.mail.search.ReceivedDateTerm;
import java.io.IOException;
import java.io.InputStream;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.eclipse.angus.mail.gimap.GmailFolder;
import org.eclipse.angus.mail.imap.IMAPFolder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * One read-only session on one account: one Store per account per cycle; each open folder uses its own
 * connection. Folders are opened lazily with {@code READ_ONLY} ({@code EXAMINE}) and kept open until
 * {@link #close()}. No method changes server state.
 *
 * <p>Every failure reaches the caller as {@link MailServerException}, with the operation, account and folder name
 * but no email content: the library exception is dropped, because its message (and its causes') may repeat server
 * responses, search terms or message data that would reach the logs through the stack trace. Only its class name and,
 * if present, a standard IMAP response code are kept. Messages expunged while they are being read are skipped.
 */
final class AngusMailboxSession implements MailboxSession {

    private static final Logger log = LoggerFactory.getLogger(AngusMailboxSession.class);

    private static final String INBOX = "INBOX";
    private static final String SENT_ATTRIBUTE = "\\Sent";

    /** Headers {@code MimeParser} reads, prefetched with the envelope. */
    private static final List<String> HEADERS = List.of("Message-ID", "In-Reply-To", "References", "List-Unsubscribe");

    /** Largest {@code maxBytes} of {@link #fetchPart}: one more byte is read, and arrays stop near the int limit. */
    static final int MAX_PART_BYTES = Integer.MAX_VALUE - 16;

    private final String accountId;
    private final Store store;
    private final MimeParser mimeParser;
    private final Map<String, IMAPFolder> openFolders = new HashMap<>();

    AngusMailboxSession(String accountId, Store store, MimeParser mimeParser) {
        this.accountId = Objects.requireNonNull(accountId, "accountId");
        this.store = Objects.requireNonNull(store, "store");
        this.mimeParser = Objects.requireNonNull(mimeParser, "mimeParser");
    }

    @Override
    public List<FolderRef> resolveFolders(List<String> configured) {
        Objects.requireNonNull(configured, "configured");
        return call("resolve folders", null, () -> {
            Map<String, FolderRef> resolved = new LinkedHashMap<>();
            Folder[] all = null;
            for (String entry : configured) {
                IMAPFolder folder;
                if (entry.startsWith("\\")) {
                    if (all == null) {
                        all = store.getDefaultFolder().list("*");
                    }
                    folder = withAttribute(all, entry);
                } else {
                    folder = asImapFolder(store.getFolder(entry));
                    if (!folder.exists()) {
                        folder = null;
                    }
                }
                if (folder == null) {
                    log.warn("Account {}: configured folder {} not found on the server, skipped", accountId, entry);
                    continue;
                }
                String name = folder.getFullName();
                resolved.putIfAbsent(name, new FolderRef(name, role(folder)));
            }
            return List.copyOf(resolved.values());
        });
    }

    @Override
    public List<String> folderNames() {
        return call("list folders", null, () -> Arrays.stream(store.getDefaultFolder().list("*"))
                .map(Folder::getFullName)
                .toList());
    }

    @Override
    public MailboxStatus status(FolderRef folder) {
        return call("status", folder, () -> {
            IMAPFolder imapFolder = open(folder);
            long uidNext = imapFolder.getUIDNext();
            return new MailboxStatus(
                    imapFolder.getUIDValidity(), uidNext > 0 ? uidNext : null, imapFolder.getMessageCount());
        });
    }

    @Override
    public List<Long> uidsSince(FolderRef folder, LocalDate since) {
        Objects.requireNonNull(since, "since");
        return call("search", folder, () -> {
            IMAPFolder imapFolder = open(folder);
            Date start = Date.from(since.atStartOfDay(ZoneId.systemDefault()).toInstant());
            Message[] messages = imapFolder.search(new ReceivedDateTerm(ComparisonTerm.GE, start));
            return uids(imapFolder, messages);
        });
    }

    @Override
    public List<Long> uidsAfter(FolderRef folder, long lastUid) {
        return call("list UIDs", folder, () -> {
            IMAPFolder imapFolder = open(folder);
            return uids(imapFolder, imapFolder.getMessagesByUID(lastUid + 1, UIDFolder.LASTUID));
        });
    }

    /** Same mechanism as {@link #uidsAfter} from the first UID: a UID-only fetch, never envelopes or flags. */
    @Override
    public List<Long> allUids(FolderRef folder) {
        return call("list all UIDs", folder, () -> {
            IMAPFolder imapFolder = open(folder);
            return uids(imapFolder, imapFolder.getMessagesByUID(1, UIDFolder.LASTUID));
        });
    }

    @Override
    public List<FetchedMessage> fetch(FolderRef folder, List<Long> uids) {
        Objects.requireNonNull(uids, "uids");
        if (uids.isEmpty()) {
            return List.of();
        }
        return call("fetch", folder, () -> {
            IMAPFolder imapFolder = open(folder);
            long[] requested = uids.stream().mapToLong(Long::longValue).toArray();
            Message[] messages = Arrays.stream(imapFolder.getMessagesByUID(requested))
                    .filter(Objects::nonNull)
                    .filter(message -> !message.isExpunged())
                    .toArray(Message[]::new);
            imapFolder.fetch(messages, fetchProfile(imapFolder));
            List<FetchedMessage> fetched = new ArrayList<>(messages.length);
            for (Message message : messages) {
                parse(imapFolder, message, fetched);
            }
            return fetched;
        });
    }

    @Override
    public List<FlagState> flags(FolderRef folder, List<Long> uids) {
        Objects.requireNonNull(uids, "uids");
        if (uids.isEmpty()) {
            return List.of();
        }
        return call("fetch flags", folder, () -> {
            IMAPFolder imapFolder = open(folder);
            long[] requested = uids.stream().mapToLong(Long::longValue).toArray();
            Message[] messages = Arrays.stream(imapFolder.getMessagesByUID(requested))
                    .filter(Objects::nonNull)
                    .filter(message -> !message.isExpunged())
                    .toArray(Message[]::new);
            FetchProfile profile = new FetchProfile();
            profile.add(UIDFolder.FetchProfileItem.UID);
            profile.add(FetchProfile.Item.FLAGS);
            imapFolder.fetch(messages, profile);
            List<FlagState> flags = new ArrayList<>(messages.length);
            for (Message message : messages) {
                try {
                    if (!message.isExpunged()) {
                        flags.add(new FlagState(imapFolder.getUID(message), message.isSet(Flags.Flag.SEEN)));
                    }
                } catch (MessageRemovedException e) {
                    log.debug("Account {}: a message was expunged while reading flags, skipped", accountId);
                }
            }
            return flags;
        });
    }

    @Override
    public Optional<byte[]> fetchPart(FolderRef folder, long uidValidity, long uid, String partPath, int maxBytes) {
        Objects.requireNonNull(partPath, "partPath");
        if (maxBytes < 0 || maxBytes > MAX_PART_BYTES) {
            throw new IllegalArgumentException("maxBytes out of range: " + maxBytes);
        }
        return call("fetch part", folder, () -> {
            IMAPFolder imapFolder;
            try {
                imapFolder = open(folder);
            } catch (FolderNotFoundException e) {
                return Optional.empty();
            }
            if (imapFolder.getUIDValidity() != uidValidity) {
                return Optional.empty();
            }
            try {
                Message message = imapFolder.getMessageByUID(uid);
                if (message == null || message.isExpunged()) {
                    return Optional.empty();
                }
                Part part = part(message, partPath);
                if (part == null) {
                    return Optional.empty();
                }
                // peek=true in the session properties: the part is fetched with BODY.PEEK[partPath]
                try (InputStream in = part.getInputStream()) {
                    return Optional.of(in.readNBytes(maxBytes + 1));
                } catch (IOException e) {
                    // no cause: its message may carry server text; the type is enough to diagnose
                    throw new MessagingException("Reading the part failed: " + e.getClass().getSimpleName());
                }
            } catch (MessageRemovedException e) {
                log.debug("Account {}: message uid {} expunged while reading a part", accountId, uid);
                return Optional.empty();
            }
        });
    }

    /**
     * The part at {@code partPath}, numbered as {@code MimeParser} numbers them: the children of a multipart at
     * path {@code p} are {@code p.1}, {@code p.2}…, and the body of a single-part message is {@code 1}. Null if the
     * path does not exist in the message.
     */
    static Part part(Message message, String partPath) throws MessagingException {
        Part current = message;
        String[] indexes = partPath.split("\\.", -1);
        for (int level = 0; level < indexes.length; level++) {
            int index;
            try {
                index = Integer.parseInt(indexes[level]);
            } catch (NumberFormatException e) {
                return null;
            }
            if (index < 1) {
                return null;
            }
            Object content = current.isMimeType("multipart/*") ? content(current) : null;
            if (content instanceof Multipart multipart) {
                if (index > multipart.getCount()) {
                    return null;
                }
                current = multipart.getBodyPart(index - 1);
            } else if (level == 0 && index == 1) {
                // a single-part message: its body is part 1 and it has no other part
                current = message;
            } else {
                return null;
            }
        }
        return current;
    }

    private static Object content(Part part) throws MessagingException {
        try {
            return part.getContent();
        } catch (IOException e) {
            throw new MessagingException("Reading the MIME structure failed: " + e.getClass().getSimpleName());
        }
    }

    @Override
    public void close() {
        for (IMAPFolder folder : openFolders.values()) {
            try {
                if (folder.isOpen()) {
                    folder.close(false); // false: never expunge
                }
            } catch (MessagingException | RuntimeException e) {
                log.debug("Account {}: closing a folder failed ({})", accountId, e.getClass().getSimpleName());
            }
        }
        openFolders.clear();
        try {
            store.close();
        } catch (MessagingException | RuntimeException e) {
            log.debug("Account {}: closing the store failed ({})", accountId, e.getClass().getSimpleName());
        }
    }

    private void parse(IMAPFolder folder, Message message, List<FetchedMessage> fetched) throws MessagingException {
        if (message.isExpunged()) {
            return;
        }
        long uid = folder.getUID(message);
        FetchedMessage result;
        try {
            result = mimeParser.parse(uid, message);
        } catch (MailServerException e) {
            if (causedByRemoval(e)) {
                log.debug("Account {}: message uid {} expunged while reading, skipped", accountId, uid);
                return;
            }
            throw e;
        }
        if (message.isExpunged()) {
            log.debug("Account {}: message uid {} expunged while reading, skipped", accountId, uid);
            return;
        }
        fetched.add(result);
    }

    /** What {@code MimeParser} reads, in one round trip; never the whole message ({@code MESSAGE}). */
    private static FetchProfile fetchProfile(IMAPFolder folder) {
        FetchProfile profile = new FetchProfile();
        profile.add(FetchProfile.Item.ENVELOPE);
        profile.add(FetchProfile.Item.FLAGS);
        profile.add(FetchProfile.Item.CONTENT_INFO);
        profile.add(UIDFolder.FetchProfileItem.UID);
        profile.add(IMAPFolder.FetchProfileItem.INTERNALDATE);
        HEADERS.forEach(profile::add);
        if (folder instanceof GmailFolder) {
            profile.add(GmailFolder.FetchProfileItem.LABELS);
        }
        return profile;
    }

    private static List<Long> uids(IMAPFolder folder, Message[] messages) throws MessagingException {
        FetchProfile profile = new FetchProfile();
        profile.add(UIDFolder.FetchProfileItem.UID);
        folder.fetch(messages, profile);
        List<Long> uids = new ArrayList<>(messages.length);
        for (Message message : messages) {
            if (message != null && !message.isExpunged()) {
                long uid = folder.getUID(message);
                if (uid > 0) {
                    uids.add(uid);
                }
            }
        }
        return uids;
    }

    /** Opens a folder read-only the first time it is used in this session. */
    private IMAPFolder open(FolderRef folder) throws MessagingException {
        Objects.requireNonNull(folder, "folder");
        IMAPFolder imapFolder = openFolders.get(folder.name());
        if (imapFolder == null) {
            imapFolder = asImapFolder(store.getFolder(folder.name()));
            imapFolder.open(Folder.READ_ONLY);
            openFolders.put(folder.name(), imapFolder);
        }
        return imapFolder;
    }

    private static IMAPFolder withAttribute(Folder[] folders, String attribute) throws MessagingException {
        for (Folder folder : folders) {
            if (folder instanceof IMAPFolder imapFolder && hasAttribute(imapFolder, attribute)) {
                return imapFolder;
            }
        }
        return null;
    }

    private static boolean hasAttribute(IMAPFolder folder, String attribute) throws MessagingException {
        String[] attributes = folder.getAttributes();
        return attributes != null && Arrays.stream(attributes).anyMatch(attribute::equalsIgnoreCase);
    }

    private static FolderRole role(IMAPFolder folder) throws MessagingException {
        if (folder.getFullName().toUpperCase(Locale.ROOT).equals(INBOX)) {
            return FolderRole.INBOX;
        }
        return hasAttribute(folder, SENT_ATTRIBUTE) ? FolderRole.SENT : FolderRole.OTHER;
    }

    private static IMAPFolder asImapFolder(Folder folder) throws MessagingException {
        if (folder instanceof IMAPFolder imapFolder) {
            return imapFolder;
        }
        throw new MessagingException("Not an IMAP folder: " + folder.getClass().getName());
    }

    private static boolean causedByRemoval(Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof MessageRemovedException) {
                return true;
            }
            if (cause.getCause() == cause) {
                break;
            }
        }
        return false;
    }

    @FunctionalInterface
    private interface ImapCall<T> {
        T call() throws MessagingException;
    }

    /**
     * Runs one IMAP operation, turning every failure into a {@link MailServerException} without content and without
     * the library exception as cause (see the class comment).
     */
    private <T> T call(String operation, FolderRef folder, ImapCall<T> call) {
        try {
            return call.call();
        } catch (MessagingException | RuntimeException e) {
            String where = folder == null ? "" : ", folder " + folder.name();
            // A MailServerException from MimeParser carries a message written by this adapter (no content) but
            // may still hold the library exception as cause: rebuild it the same way, so the cause is dropped too.
            String detail = e instanceof MailServerException wrapped
                    ? wrapped.getMessage() + " (" + ImapFailure.describe(wrapped.getCause()) + ")"
                    : ImapFailure.describe(e);
            // Classify from the library chain; a reason the adapter already set is kept as the fallback.
            SyncFailureReason reason = e instanceof MailServerException wrapped
                    ? ImapFailure.classify(wrapped.getCause(), wrapped.reason())
                    : ImapFailure.classify(e, SyncFailureReason.OTHER);
            throw new MailServerException(
                    "IMAP %s failed for account %s%s: %s".formatted(operation, accountId, where, detail), reason);
        }
    }
}
