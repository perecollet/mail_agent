package dev.perecollet.mailagent.sync.application.service;

import java.time.Period;
import java.util.Objects;

/**
 * Settings of the sync use case, free of configuration framework types.
 *
 * @param batchSize              messages fetched and stored per transaction
 * @param initialWindow          how far back the first sync of a folder goes
 * @param maxBodyChars           bodies and attachment text are truncated to this length
 * @param maxAttachmentSizeBytes larger attachments are not downloaded for text extraction
 */
public record SyncSettings(int batchSize, Period initialWindow, int maxBodyChars, long maxAttachmentSizeBytes) {

    public SyncSettings {
        if (batchSize < 1) {
            throw new IllegalArgumentException("batchSize must be positive: " + batchSize);
        }
        Objects.requireNonNull(initialWindow, "initialWindow");
        if (initialWindow.isZero() || initialWindow.isNegative()) {
            throw new IllegalArgumentException("initialWindow must be positive: " + initialWindow);
        }
        if (maxBodyChars < 1) {
            throw new IllegalArgumentException("maxBodyChars must be positive: " + maxBodyChars);
        }
        if (maxAttachmentSizeBytes < 1) {
            throw new IllegalArgumentException("maxAttachmentSizeBytes must be positive: " + maxAttachmentSizeBytes);
        }
    }
}
