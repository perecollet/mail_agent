package dev.perecollet.mailagent.architecture.fixtures.mailcalls;

import jakarta.mail.Flags;
import jakarta.mail.Message;
import jakarta.mail.MessagingException;

/** Violates: changes a flag on the server. Never executed. */
public class MessageFlagger {
    void markSeen(Message message) throws MessagingException {
        message.setFlag(Flags.Flag.SEEN, true);
    }
}
