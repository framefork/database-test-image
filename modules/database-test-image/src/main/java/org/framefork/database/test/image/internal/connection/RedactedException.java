package org.framefork.database.test.image.internal.connection;

import java.io.Serial;
import java.sql.SQLException;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * A copy of a driver's exception whose message quoted the JDBC URL, with the URL redacted. It keeps the stack trace, the causes and the suppressed
 * exceptions, each redacted the same way. The copy of an {@link SQLException} is an {@link SQLException} with the same SQLState and vendor code. A copy
 * whose class differs from the original's starts its message with the original's class name.
 */
final class RedactedException extends Exception
{

    @Serial
    private static final long serialVersionUID = 1L;

    private RedactedException(String originalType, @Nullable String message)
    {
        super(message == null ? originalType : originalType + ": " + message);
    }

    /** Returns the exception itself when no message in its chain quotes the URL, otherwise a redacted copy of the whole chain. */
    static Throwable of(Throwable exception, String url)
    {
        if (!quotes(exception, url, Collections.newSetFromMap(new IdentityHashMap<>()))) {
            return exception;
        }
        return copy(exception, url, Collections.newSetFromMap(new IdentityHashMap<>()));
    }

    private static boolean quotes(@Nullable Throwable exception, String url, Set<Throwable> seen)
    {
        if (exception == null || !seen.add(exception)) {
            return false;
        }
        String message = exception.getMessage();
        if (message != null && !JdbcUrl.redact(message, url).equals(message)) {
            return true;
        }
        for (Throwable suppressed : exception.getSuppressed()) {
            if (quotes(suppressed, url, seen)) {
                return true;
            }
        }
        return quotes(exception.getCause(), url, seen);
    }

    private static Throwable copy(Throwable exception, String url, Set<Throwable> seen)
    {
        seen.add(exception);
        String original = exception.getMessage();
        String message = original == null ? null : JdbcUrl.redact(original, url);
        Throwable copy;
        if (exception instanceof SQLException sql) {
            String type = exception.getClass() == SQLException.class ? null : exception.getClass().getName();
            copy = new SQLException(type == null ? message : message == null ? type : type + ": " + message, sql.getSQLState(), sql.getErrorCode());
        } else {
            copy = new RedactedException(exception.getClass().getName(), message);
        }
        copy.setStackTrace(exception.getStackTrace());
        Throwable cause = exception.getCause();
        if (cause != null && !seen.contains(cause)) {
            copy.initCause(copy(cause, url, seen));
        }
        for (Throwable suppressed : exception.getSuppressed()) {
            if (!seen.contains(suppressed)) {
                copy.addSuppressed(copy(suppressed, url, seen));
            }
        }
        return copy;
    }
}
