package dev.perecollet.mailagent.sync.adapter.out.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import dev.perecollet.mailagent.TestcontainersConfiguration;
import dev.perecollet.mailagent.sync.application.port.out.SyncStateRepository;
import dev.perecollet.mailagent.sync.domain.FolderRef;
import dev.perecollet.mailagent.sync.domain.FolderRole;
import dev.perecollet.mailagent.sync.domain.SyncKind;
import dev.perecollet.mailagent.sync.domain.SyncRunResult;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.time.Instant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.jdbc.test.autoconfigure.JdbcTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Proves that a constraint violation does not echo the failing row, which may hold email content, in the
 * exception chain: neither the logs nor {@code sync_run.error_message} can then receive it (design §10).
 */
@JdbcTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import({JdbcSyncStateRepository.class, TestcontainersConfiguration.class})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class PostgresErrorDetailIT {

    private static final String ROW_CONTENT = "row-content-marker-4f2a";
    private static final Instant AT = Instant.parse("2026-03-01T09:00:00Z");

    @Autowired
    private SyncStateRepository repository;

    @Autowired
    private JdbcClient jdbc;

    @BeforeEach
    void cleanTables() {
        jdbc.sql("TRUNCATE email_attachment, email, sync_run, mail_folder, mail_account CASCADE").update();
    }

    @Test
    void constraintViolationDoesNotExposeTheFailingRow() {
        long folderId = repository.loadOrCreate("test", new FolderRef("INBOX", FolderRole.INBOX)).folderId();

        Throwable thrown = violateCheckConstraint(folderId);

        assertThat(thrown).isInstanceOf(DataIntegrityViolationException.class);
        assertThat(stackTrace(thrown))
                .contains("violates check constraint")
                .doesNotContain(ROW_CONTENT, "Failing row");
    }

    @Test
    void recordedFailureOfAConstraintViolationDoesNotStoreTheFailingRow() {
        long folderId = repository.loadOrCreate("test", new FolderRef("INBOX", FolderRole.INBOX)).folderId();
        Throwable thrown = violateCheckConstraint(folderId);
        String described = thrown.getClass().getSimpleName() + ": " + thrown.getMessage();

        repository.recordRun(SyncRunResult.failure(folderId, SyncKind.INCREMENTAL, AT, AT, 0, described));

        String stored = jdbc.sql("SELECT error_message FROM sync_run").query(String.class).single();
        assertThat(stored).contains("violates check constraint").doesNotContain(ROW_CONTENT, "Failing row");
    }

    /** Inserts a run whose kind breaks the CHECK constraint; the row carries {@link #ROW_CONTENT}. */
    private Throwable violateCheckConstraint(long folderId) {
        return catchThrowable(() -> jdbc.sql("""
                        INSERT INTO sync_run (folder_id, kind, status, error_message)
                        VALUES (:folderId, 'UNKNOWN', 'FAILED', :content)""")
                .param("folderId", folderId)
                .param("content", ROW_CONTENT)
                .update());
    }

    private static String stackTrace(Throwable e) {
        StringWriter out = new StringWriter();
        e.printStackTrace(new PrintWriter(out));
        return out.toString();
    }
}
