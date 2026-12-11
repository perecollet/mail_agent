package dev.perecollet.mailagent.telegram.application.port.out;

/** The mail server could not be reached or failed while downloading an attachment. Carries no email content. */
public class AttachmentDownloadException extends RuntimeException {

    public AttachmentDownloadException(String message) {
        super(message);
    }
}
