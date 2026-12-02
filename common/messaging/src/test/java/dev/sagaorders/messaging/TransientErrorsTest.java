package dev.sagaorders.messaging;

import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.jdbc.CannotGetJdbcConnectionException;
import org.springframework.kafka.listener.ListenerExecutionFailedException;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.transaction.TransactionSystemException;
import org.springframework.util.backoff.BackOffExecution;

import java.sql.SQLException;

import static org.assertj.core.api.Assertions.assertThat;

class TransientErrorsTest {

    /** What a listener failure looks like by the time it reaches the error handler. */
    private static Throwable fromListener(Throwable cause) {
        return new ListenerExecutionFailedException("listener failed", cause);
    }

    @Test
    void databaseOutagesAndConflictsAreTransient() {
        assertThat(TransientErrors.isTransient(fromListener(
                new CannotGetJdbcConnectionException("pool exhausted", new SQLException("reset", "08006"))))).isTrue();
        assertThat(TransientErrors.isTransient(fromListener(
                new CannotCreateTransactionException("no connection")))).isTrue();
        assertThat(TransientErrors.isTransient(fromListener(
                new OptimisticLockingFailureException("saga changed concurrently")))).isTrue();
        // A COMMIT that failed because the connection was reset arrives untranslated.
        assertThat(TransientErrors.isTransient(fromListener(new TransactionSystemException("commit failed",
                new SQLException("An I/O error occurred while sending to the backend.", "08006"))))).isTrue();
        assertThat(TransientErrors.isTransient(new SQLException("deadlock detected", "40P01"))).isTrue();
        assertThat(TransientErrors.isTransient(new SQLException("terminating connection", "57P01"))).isTrue();
    }

    @Test
    void bugsBadDataAndPoisonAreNot() {
        assertThat(TransientErrors.isTransient(fromListener(new IllegalStateException("bug")))).isFalse();
        assertThat(TransientErrors.isTransient(fromListener(new DataIntegrityViolationException("check violated",
                new SQLException("violates check constraint", "23514"))))).isFalse();
        assertThat(TransientErrors.isTransient(fromListener(new PoisonMessageException("bad json", null)))).isFalse();
    }

    @Test
    void transientRetriesNeverRunOutAndWaitAtMostThirtySeconds() {
        BackOffExecution execution = MessagingAutoConfiguration.untilItWorks().start();
        long last = 0;
        for (int i = 0; i < 1_000; i++) {
            last = execution.nextBackOff();
            assertThat(last).isNotEqualTo(BackOffExecution.STOP);
        }
        assertThat(last).isEqualTo(30_000);
    }
}
