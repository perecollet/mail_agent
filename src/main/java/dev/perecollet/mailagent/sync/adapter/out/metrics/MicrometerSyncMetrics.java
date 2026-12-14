package dev.perecollet.mailagent.sync.adapter.out.metrics;

import dev.perecollet.mailagent.sync.application.port.out.SyncMetrics;
import dev.perecollet.mailagent.sync.domain.SyncFailureReason;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * {@link SyncMetrics} on Micrometer (design §14). Tags are limited to the account id, the configured folder name,
 * the outcome and the failure reason, all bounded by configuration or enums.
 *
 * <p>Every meter that depends only on the account is registered at construction for each configured account, so
 * the series exist (and {@code last.success} reads 0, "never") before the first cycle. Gauges hold their value
 * through a weak reference, so the backing {@link AtomicLong}s are kept here.
 */
public class MicrometerSyncMetrics implements SyncMetrics {

    static final String SYNC_DURATION = "mailagent.sync.duration";
    static final String MESSAGES_FETCHED = "mailagent.sync.messages.fetched";
    static final String ERRORS = "mailagent.sync.errors";
    static final String LAST_SUCCESS = "mailagent.sync.last.success";
    static final String RECONCILE_DELETED = "mailagent.sync.reconcile.deleted";

    static final String ACCOUNT = "account";
    static final String FOLDER = "folder";
    static final String OUTCOME = "outcome";
    static final String REASON = "reason";
    static final String SUCCESS = "success";
    static final String FAILURE = "failure";

    private final MeterRegistry registry;
    private final Map<String, AtomicLong> lastSuccess = new ConcurrentHashMap<>();

    public MicrometerSyncMetrics(MeterRegistry registry, List<String> accounts) {
        this.registry = Objects.requireNonNull(registry, "registry");
        accounts.forEach(this::register);
    }

    private void register(String account) {
        timer(account, SUCCESS);
        timer(account, FAILURE);
        for (SyncFailureReason reason : SyncFailureReason.values()) {
            errors(account, reason);
        }
        reconcileDeleted(account);
        lastSuccess(account);
    }

    @Override
    public void accountSynced(String account, Duration duration, boolean succeeded, Instant finishedAt) {
        timer(account, succeeded ? SUCCESS : FAILURE).record(duration);
        if (succeeded) {
            lastSuccess(account).set(finishedAt.getEpochSecond());
        }
    }

    @Override
    public void messagesFetched(String account, String folder, int count) {
        Counter.builder(MESSAGES_FETCHED)
                .description("Messages stored by successful incremental folder passes")
                .tags(ACCOUNT, account, FOLDER, folder)
                .register(registry)
                .increment(count);
    }

    @Override
    public void error(String account, SyncFailureReason reason) {
        errors(account, reason).increment();
    }

    @Override
    public void reconcileDeleted(String account, int count) {
        reconcileDeleted(account).increment(count);
    }

    private Timer timer(String account, String outcome) {
        return Timer.builder(SYNC_DURATION)
                .description("Duration of one full sync of one account")
                .tags(ACCOUNT, account, OUTCOME, outcome)
                .register(registry);
    }

    private Counter errors(String account, SyncFailureReason reason) {
        return Counter.builder(ERRORS)
                .description("Failed account opens and folder passes, by classified reason")
                .tags(ACCOUNT, account, REASON, reason.name().toLowerCase(Locale.ROOT))
                .register(registry);
    }

    private Counter reconcileDeleted(String account) {
        return Counter.builder(RECONCILE_DELETED)
                .description("Emails marked deleted by reconciliation")
                .tags(ACCOUNT, account)
                .register(registry);
    }

    private AtomicLong lastSuccess(String account) {
        return lastSuccess.computeIfAbsent(account, id -> {
            AtomicLong value = new AtomicLong();
            Gauge.builder(LAST_SUCCESS, value, AtomicLong::get)
                    .description("Epoch seconds of the last successful sync of the account; 0 = never")
                    .baseUnit("seconds")
                    .tags(ACCOUNT, id)
                    .register(registry);
            return value;
        });
    }
}
