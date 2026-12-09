package dev.perecollet.mailagent.architecture.fixtures.mailcalls;

import jakarta.mail.Message;
import jakarta.mail.MessagingException;
import jakarta.mail.Transport;

/** Violates: sends mail. Never executed. */
public class TransportUser {
    void send(Message message) throws MessagingException {
        Transport.send(message);
    }
}
