package dev.perecollet.mailagent.sync.domain;

/**
 * The read status of one message as the server reports it now (design §5.3).
 *
 * @param uid  IMAP UID within the folder's current UIDVALIDITY
 * @param seen the {@code \Seen} flag
 */
public record FlagState(long uid, boolean seen) {

    public FlagState {
        if (uid < 1) {
            throw new IllegalArgumentException("uid must be positive: " + uid);
        }
    }
}
