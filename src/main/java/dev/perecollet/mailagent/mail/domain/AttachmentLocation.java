package dev.perecollet.mailagent.mail.domain;

import java.util.Objects;

/**
 * Where an indexed attachment lives on the IMAP server, so the bot can download it (design §9). The email it
 * belongs to was live in the index when this was read; the server may still have changed since.
 *
 * @param uidValidity UIDVALIDITY of the folder when the email was indexed; a different value means the UID is stale
 * @param partPath    IMAP part path of the attachment, e.g. {@code 2} or {@code 2.1}
 * @param filename    the name to send the file with; null if the email did not give one
 * @param sizeBytes   size reported by the server (encoded); null if unknown
 */
public record AttachmentLocation(
        long attachmentId,
        String account,
        String folder,
        long uidValidity,
        long uid,
        String partPath,
        String filename,
        String contentType,
        Long sizeBytes) {

    public AttachmentLocation {
        Objects.requireNonNull(account, "account");
        Objects.requireNonNull(folder, "folder");
        Objects.requireNonNull(partPath, "partPath");
        Objects.requireNonNull(contentType, "contentType");
        if (uid < 1) {
            throw new IllegalArgumentException("uid must be positive");
        }
        if (!partPath.matches("[1-9][0-9]*(\\.[1-9][0-9]*)*")) {
            throw new IllegalArgumentException("invalid part path");
        }
        if (sizeBytes != null && sizeBytes < 0) {
            throw new IllegalArgumentException("sizeBytes must not be negative");
        }
    }
}
