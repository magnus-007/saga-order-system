package dev.sagaorders.messaging;

import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.RecoverableDataAccessException;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.transaction.CannotCreateTransactionException;

import java.sql.SQLException;
import java.sql.SQLRecoverableException;
import java.sql.SQLTransientException;

/**
 * Decides whether a handler failure will go away on its own (the database is unreachable, a
 * lock or version conflict) as opposed to a bug or bad data. Transient failures are retried
 * until they succeed and never dead-lettered (ADR-0012): a dead-lettered reply after the pivot
 * would strand its saga, because the re-sent command is deduplicated and never answered again.
 */
public final class TransientErrors {

    private TransientErrors() {
    }

    public static boolean isTransient(Throwable error) {
        for (Throwable t = error; t != null; t = t.getCause() == t ? null : t.getCause()) {
            if (t instanceof PoisonMessageException) {
                return false;
            }
            if (t instanceof TransientDataAccessException          // incl. optimistic-lock conflicts
                    || t instanceof DataAccessResourceFailureException // incl. no connection
                    || t instanceof RecoverableDataAccessException
                    || t instanceof CannotCreateTransactionException
                    || t instanceof SQLTransientException
                    || t instanceof SQLRecoverableException) {
                return true;
            }
            if (t instanceof SQLException sql && transientSqlState(sql.getSQLState())) {
                return true;
            }
        }
        return false;
    }

    /**
     * SQLSTATE classes that describe the connection or the server rather than the statement:
     * 08 connection exception, 40 transaction rollback (serialization failure, deadlock),
     * 53 insufficient resources, 57P operator intervention (shutdown), 55P03 lock not available.
     * A failed COMMIT after a connection reset lands here too; the retry is safe because the
     * inbox turns an already-committed message into a duplicate.
     */
    private static boolean transientSqlState(String state) {
        return state != null && (state.startsWith("08") || state.startsWith("40") || state.startsWith("53")
                || state.startsWith("57P") || state.equals("55P03"));
    }
}
