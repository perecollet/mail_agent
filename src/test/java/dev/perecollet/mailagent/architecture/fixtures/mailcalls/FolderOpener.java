package dev.perecollet.mailagent.architecture.fixtures.mailcalls;

import jakarta.mail.Folder;
import jakarta.mail.MessagingException;

/** Violates: opens and closes a folder outside the mailbox session. Never executed. */
public class FolderOpener {
    void open(Folder folder) throws MessagingException {
        folder.open(Folder.READ_ONLY);
        folder.close(false);
    }
}
