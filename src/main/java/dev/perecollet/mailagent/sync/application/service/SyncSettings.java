package dev.perecollet.mailagent.sync.application.service;

import java.time.Duration;
import java.time.Period;
import java.util.Objects;

/**
 * Settings of the sync use case, free of configuration framework types.
 *
 * @param batchSize              messages fetched and stored per transaction
 * @param initialWindow          how far back the first sync of a folder goes
 * @param maxBodyChars           bodies and attachment text are truncated to this length
 * @param maxAttachmentSizeBytes larger attachments are not downloaded for text extraction
 * @param flagsWindow            read status is refreshed for emails received within this window
 * @param runRetention           {@code sync_run} rows older than this are deleted daily
 */
public record SyncSettings(
        int batchSize,
        Period initialWindow,
        int maxBodyChars,
        long maxAttachmentSizeBytes,
        Duration flagsWindow,
        Duration runRetention) {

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
        Objects.requireNonNull(flagsWindow, "flagsWindow");
        if (flagsWindow.isZero() || flagsWindow.isNegative()) {
            throw new IllegalArgumentException("flagsWindow must be positive: " + flagsWindow);
        }
        Objects.requireNonNull(runRetention, "runRetention");
        if (runRetention.isZero() || runRetention.isNegative()) {
            throw new IllegalArgumentException("runRetention must be positive: " + runRetention);
        }
    }
}
