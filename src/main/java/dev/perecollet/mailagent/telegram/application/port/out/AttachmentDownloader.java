package dev.perecollet.mailagent.telegram.application.port.out;

import java.util.Arrays;
import java.util.Objects;

/**
 * Downloads one attachment from its mail server, for the bot's "download attachment" button (design §9). The bot
 * sends the bytes to the user itself; they never reach the model.
 *
 * <p>Implemented by {@code sync.adapter.out.imap}: the only out port used across contexts. Implementations follow the
 * read-only contract of the mail servers: the folder is opened read-only and the part fetched with
 * {@code BODY.PEEK}, so downloading never marks the email as read.
 */
public interface AttachmentDownloader {

    /**
     * Downloads the part, reading at most {@code maxBytes} decoded bytes.
     *
     * @throws AttachmentDownloadException if the server cannot be reached or fails
     */
    Result download(Source source, int maxBytes);

    /**
     * Where the attachment lives.
     *
     * @param uidValidity the folder's UIDVALIDITY when the email was indexed; if the server reports another one, the
     *                    UID no longer names the same message
     * @param partPath    IMAP part path, e.g. {@code 2.1}
     */
    record Source(String account, String folder, long uidValidity, long uid, String partPath) {

        public Source {
            Objects.requireNonNull(account, "account");
            Objects.requireNonNull(folder, "folder");
            Objects.requireNonNull(partPath, "partPath");
        }
    }

    /** What the download found. */
    sealed interface Result {
    }

    /**
     * The decoded content of the part. The array is handed over, not copied (it may be tens of megabytes): neither
     * side changes it afterwards.
     */
    record Downloaded(byte[] content) implements Result {

        public Downloaded {
            Objects.requireNonNull(content, "content");
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof Downloaded that && Arrays.equals(content, that.content);
        }

        @Override
        public int hashCode() {
            return Arrays.hashCode(content);
        }

        @Override
        public String toString() {
            return "Downloaded[" + content.length + " bytes]";
        }
    }

    /**
     * The attachment is no longer on the server: the account is no longer configured, the folder is gone, its
     * UIDVALIDITY changed, the message was deleted or the part does not exist.
     */
    record Gone() implements Result {
    }

    /** The part is larger than the limit; nothing is returned. */
    record TooLarge() implements Result {
    }
}
