package dev.perecollet.mailagent.sync.adapter.in.scheduler;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.ThrowableProxyUtil;
import ch.qos.logback.core.read.ListAppender;
import dev.perecollet.mailagent.sync.application.port.in.CleanupSyncRuns;
import dev.perecollet.mailagent.sync.application.port.in.ReconcileMailbox;
import dev.perecollet.mailagent.sync.application.port.in.SyncMailbox;
import dev.perecollet.mailagent.sync.application.port.out.MailServerException;
import dev.perecollet.mailagent.sync.domain.MailAccount;
import dev.perecollet.mailagent.sync.domain.MailAccounts;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.slf4j.LoggerFactory;

class SyncSchedulerTest {

    private static final String PASSWORD = "invented-password-value";

    private final MailAccount first = account("first");
    private final MailAccount second = account("second");
    private final MailAccount third = account("third");
    private final SyncMailbox syncMailbox = mock(SyncMailbox.class);
    private final ReconcileMailbox reconcileMailbox = mock(ReconcileMailbox.class);
    private final CleanupSyncRuns cleanupSyncRuns = mock(CleanupSyncRuns.class);
    private final SyncScheduler scheduler =
            new SyncScheduler(syncMailbox, reconcileMailbox, cleanupSyncRuns, new MailAccounts(List.of(first, second, third)));

    @Test
    void synchronizesEveryAccountInConfiguredOrder() {
        scheduler.syncAll();

        InOrder order = inOrder(syncMailbox);
        order.verify(syncMailbox).syncAccount(first);
        order.verify(syncMailbox).syncAccount(second);
        order.verify(syncMailbox).syncAccount(third);
        verifyNoMoreInteractions(syncMailbox);
    }

    @Test
    void anAccountThatFailsDoesNotStopTheOthers() {
        doThrow(new MailServerException("Cannot connect")).when(syncMailbox).syncAccount(first);
        doThrow(new IllegalStateException("unexpected")).when(syncMailbox).syncAccount(second);

        assertThatCode(scheduler::syncAll).doesNotThrowAnyException();

        verify(syncMailbox).syncAccount(first);
        verify(syncMailbox).syncAccount(second);
        verify(syncMailbox).syncAccount(third);
    }

    @Test
    void aFailureOfEveryAccountStillDoesNotEscape() {
        doThrow(new RuntimeException("down")).when(syncMailbox).syncAccount(any());

        assertThatCode(scheduler::syncAll).doesNotThrowAnyException();
    }

    @Test
    void synchronizesEachAccountExactlyOncePerCycle() {
        scheduler.syncAll();

        verify(syncMailbox, times(3)).syncAccount(any());
    }

    @Test
    void whatIsLoggedForAFailingAccountNeverContainsItsCredentials() {
        Logger logger = (Logger) LoggerFactory.getLogger(SyncScheduler.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            doThrow(new MailServerException("Cannot connect to the IMAP server of account second"))
                    .when(syncMailbox).syncAccount(second);

            scheduler.syncAll();
        } finally {
            logger.detachAppender(appender);
        }

        List<String> logged = appender.list.stream()
                .map(event -> event.getFormattedMessage() + "\n" + ThrowableProxyUtil.asString(event.getThrowableProxy()))
                .toList();
        assertThat(logged).anySatisfy(entry -> assertThat(entry).contains("second"));
        assertThat(logged).noneSatisfy(entry -> assertThat(entry).contains(PASSWORD));
    }

    // --- daily reconciliation and cleanup ---

    @Test
    void reconcilesEveryAccountInOrderThenCleansUp() {
        scheduler.reconcileAll();

        InOrder order = inOrder(reconcileMailbox, cleanupSyncRuns);
        order.verify(reconcileMailbox).reconcileAccount(first);
        order.verify(reconcileMailbox).reconcileAccount(second);
        order.verify(reconcileMailbox).reconcileAccount(third);
        order.verify(cleanupSyncRuns).cleanup();
        verifyNoMoreInteractions(reconcileMailbox, cleanupSyncRuns);
        verifyNoInteractions(syncMailbox);
    }

    @Test
    void anAccountThatFailsToReconcileDoesNotStopTheOthersOrTheCleanup() {
        doThrow(new MailServerException("Cannot connect")).when(reconcileMailbox).reconcileAccount(first);
        doThrow(new IllegalStateException("unexpected")).when(reconcileMailbox).reconcileAccount(second);

        assertThatCode(scheduler::reconcileAll).doesNotThrowAnyException();

        verify(reconcileMailbox).reconcileAccount(third);
        verify(cleanupSyncRuns).cleanup();
    }

    @Test
    void aFailingCleanupDoesNotEscape() {
        doThrow(new IllegalStateException("database down")).when(cleanupSyncRuns).cleanup();

        assertThatCode(scheduler::reconcileAll).doesNotThrowAnyException();

        verify(reconcileMailbox, times(3)).reconcileAccount(any());
    }

    @Test
    void whatReconciliationLogsNeverContainsCredentials() {
        Logger logger = (Logger) LoggerFactory.getLogger(SyncScheduler.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            doThrow(new MailServerException("Cannot connect to the IMAP server of account second"))
                    .when(reconcileMailbox).reconcileAccount(second);

            scheduler.reconcileAll();
        } finally {
            logger.detachAppender(appender);
        }

        List<String> logged = appender.list.stream()
                .map(event -> event.getFormattedMessage() + "\n" + ThrowableProxyUtil.asString(event.getThrowableProxy()))
                .toList();
        assertThat(logged).anySatisfy(entry -> assertThat(entry).contains("second"));
        assertThat(logged).noneSatisfy(entry -> assertThat(entry).contains(PASSWORD));
    }

    private static MailAccount account(String id) {
        return new MailAccount(
                id, "imap.example.invalid", 993, true, "user@example.invalid", PASSWORD,
                List.of("user@example.invalid"), List.of("INBOX"));
    }
}
