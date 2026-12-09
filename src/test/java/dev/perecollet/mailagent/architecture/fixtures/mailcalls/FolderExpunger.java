package dev.perecollet.mailagent.architecture.fixtures.mailcalls;

import jakarta.mail.Folder;
import jakarta.mail.MessagingException;

/** Violates: expunges a folder. Never executed. */
public class FolderExpunger {
    void purge(Folder folder) throws MessagingException {
        folder.expunge();
    }
}
