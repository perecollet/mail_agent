package dev.perecollet.mailagent.architecture.fixtures.mailcalls;

import jakarta.mail.Folder;
import jakarta.mail.MessagingException;

/** Compliant with the call rules: only reads. Never executed. */
public class ReadOnlyReader {
    int count(Folder folder) throws MessagingException {
        return folder.getMessageCount();
    }
}
