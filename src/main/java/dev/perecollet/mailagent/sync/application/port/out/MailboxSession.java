package dev.perecollet.mailagent.sync.application.port.out;

import dev.perecollet.mailagent.sync.domain.FetchedMessage;
import dev.perecollet.mailagent.sync.domain.FlagState;
import dev.perecollet.mailagent.sync.domain.FolderRef;
import dev.perecollet.mailagent.sync.domain.MailboxStatus;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

/**
 * One read-only session on one account, used for a whole sync cycle; an implementation may use several
 * connections (for example one per open folder). Follows the read-only contract of {@link MailServerReader}.
 * Every method throws {@link MailServerException} when the server fails.
 */
public interface MailboxSession extends AutoCloseable {

    /**
     * Resolves configured folder names to the folders on the server. Special-use attributes such as
     * {@code \Sent} are resolved to the real folder name (RFC 6154); folders that do not exist are skipped.
     */
    List<FolderRef> resolveFolders(List<String> configured);

    /**
     * Full names of every folder the server lists ({@code LIST "" "*"}), whether configured or not, for
     * reconciliation of stored folders that disappeared (design §5.4).
     */
    List<String> folderNames();

    /** UIDVALIDITY, UIDNEXT and message count of a folder. */
    MailboxStatus status(FolderRef folder);

    /** UIDs of the messages received on or after {@code since} ({@code UID SEARCH SINCE}), for the first sync. */
    List<Long> uidsSince(FolderRef folder, LocalDate since);

    /**
     * UIDs above {@code lastUid}. Servers may also return the last message even when its UID is not above
     * {@code lastUid}, so callers filter the result again.
     */
    List<Long> uidsAfter(FolderRef folder, long lastUid);

    /** Fetches the given messages without marking them as read. UIDs no longer on the server are skipped. */
    List<FetchedMessage> fetch(FolderRef folder, List<Long> uids);

    /**
     * UIDs of every message in the folder ({@code UID FETCH 1:* (UID)}), for reconciliation. Only UIDs are read.
     */
    List<Long> allUids(FolderRef folder);

    /**
     * Reads the current {@code \Seen} flag of the given messages ({@code UID FETCH … FLAGS}) without changing it.
     * UIDs no longer on the server are absent from the result.
     */
    List<FlagState> flags(FolderRef folder, List<Long> uids);

    /**
     * The decoded content of one MIME part ({@code BODY.PEEK[partPath]}), without marking the message as read.
     * At most {@code maxBytes + 1} bytes are read, so a caller can tell that the part is larger than
     * {@code maxBytes}. Empty when the attachment is no longer there: the folder does not exist, its UIDVALIDITY is
     * not {@code uidValidity}, the message was deleted or it has no such part.
     *
     * @param partPath IMAP part path as {@code MimeParser} produced it: {@code 1} for a single-part message,
     *                 {@code 2.1} for the first child of the second part
     */
    Optional<byte[]> fetchPart(FolderRef folder, long uidValidity, long uid, String partPath, int maxBytes);

    /** Closes the session and its connections; failures are not reported to the caller. */
    @Override
    void close();
}
