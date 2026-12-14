package dev.perecollet.mailagent.sync.application.service;

import dev.perecollet.mailagent.sync.application.port.out.SyncMetrics;
import dev.perecollet.mailagent.sync.domain.SyncFailureReason;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/** In-memory {@link SyncMetrics} that records every call, for the service tests. */
final class RecordingSyncMetrics implements SyncMetrics {

    record AccountSynced(String account, Duration duration, boolean succeeded, Instant finishedAt) {
    }

    record Fetched(String account, String folder, int count) {
    }

    record Error(String account, SyncFailureReason reason) {
    }

    record Deleted(String account, int count) {
    }

    final List<AccountSynced> synced = new ArrayList<>();
    final List<Fetched> fetched = new ArrayList<>();
    final List<Error> errors = new ArrayList<>();
    final List<Deleted> deleted = new ArrayList<>();

    @Override
    public void accountSynced(String account, Duration duration, boolean succeeded, Instant finishedAt) {
        synced.add(new AccountSynced(account, duration, succeeded, finishedAt));
    }

    @Override
    public void messagesFetched(String account, String folder, int count) {
        fetched.add(new Fetched(account, folder, count));
    }

    @Override
    public void error(String account, SyncFailureReason reason) {
        errors.add(new Error(account, reason));
    }

    @Override
    public void reconcileDeleted(String account, int count) {
        deleted.add(new Deleted(account, count));
    }
}
