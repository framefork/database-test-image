package org.framefork.database.test.image.gradle.internal;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;
import java.util.function.Supplier;
import org.gradle.api.GradleException;
import org.jspecify.annotations.Nullable;

/**
 * Copies a worker's failure into {@link GradleException}s. Gradle closes the worker's class loader when the work ends, and inspects the failure's classes
 * afterwards, to send them to its client. A class that has not loaded all it refers to by then, as many exceptions of JDBC drivers have not, makes that
 * fail with a {@link NoClassDefFoundError}, after which Gradle prints BUILD FAILED and still exits with 0.
 *
 * <p>Exceptions of the JDK are copied too: some hold others in fields of their own, as {@code SQLException} does.
 */
final class WorkerFailures
{

    private final Set<Throwable> copied = Collections.newSetFromMap(new IdentityHashMap<>());

    private WorkerFailures()
    {
    }

    /**
     * The failure, its causes and its suppressed exceptions as {@link GradleException}s with the same messages and stack traces. A
     * {@link GradleException} keeps its message as it is. Any other failure becomes the cause of one with its message, and the message of each copy of
     * such an exception starts with the name of its class.
     */
    static GradleException withoutWorkerClasses(Throwable failure)
    {
        GradleException copy = new WorkerFailures().copy(failure);
        if (failure instanceof GradleException) {
            return copy;
        }
        String message = read(failure::getMessage);
        // The message of an error, such as the name of a class that is missing, says little without the error's class.
        return new GradleException(failure instanceof Error || message == null || message.isBlank() ? description(failure) : message, copy);
    }

    private GradleException copy(Throwable failure)
    {
        copied.add(failure);
        String message = failure instanceof GradleException ? read(failure::getMessage) : null;
        GradleException copy = new GradleException(message != null ? message : description(failure), copyOnce(read(failure::getCause)));
        StackTraceElement[] stackTrace = read(failure::getStackTrace);
        if (stackTrace != null) {
            copy.setStackTrace(stackTrace);
        }
        for (Throwable suppressed : failure.getSuppressed()) {
            GradleException suppressedCopy = copyOnce(suppressed);
            if (suppressedCopy != null) {
                copy.addSuppressed(suppressedCopy);
            }
        }
        return copy;
    }

    /** {@code null} also for a failure that is copied elsewhere in the tree already, so a cycle of causes ends. */
    private @Nullable GradleException copyOnce(@Nullable Throwable failure)
    {
        return failure == null || copied.contains(failure) ? null : copy(failure);
    }

    private static String description(Throwable failure)
    {
        String description = read(failure::toString);
        return description != null ? description : failure.getClass().getName();
    }

    /** {@code null} when the exception's own method fails. */
    private static <T> @Nullable T read(Supplier<? extends @Nullable T> method)
    {
        try {
            return method.get();
        } catch (Throwable e) {
            return null;
        }
    }

}
