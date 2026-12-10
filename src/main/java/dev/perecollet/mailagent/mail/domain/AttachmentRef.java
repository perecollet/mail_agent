package dev.perecollet.mailagent.mail.domain;

/** An attachment as the agent sees it: the bot downloads it by id, never the model (design §9). */
public record AttachmentRef(long id, String filename, String contentType, long sizeBytes) {

    public AttachmentRef {
        if (sizeBytes < 0) {
            throw new IllegalArgumentException("sizeBytes must not be negative");
        }
    }
}
