package dev.perecollet.mailagent.mail.application.port.out;

/** One attachment of an indexed email. */
public record AttachmentRow(long id, long emailId, String filename, String contentType, long sizeBytes) {
}
