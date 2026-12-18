package org.framefork.database.test.image.gradle.internal;

import org.gradle.api.GradleException;

/** Helpers of the work actions. */
final class Workers
{

    private Workers()
    {
    }

    /**
     * Runs the work with {@code classLoader} as the thread's context class loader, which the Cloud SQL connector and {@code ServiceLoader} look classes
     * up through. Whatever it fails with leaves as a {@link GradleException} without the worker's classes, see {@link WorkerFailures}.
     */
    static void withContextClassLoader(ClassLoader classLoader, Work work)
    {
        Thread thread = Thread.currentThread();
        ClassLoader previous = thread.getContextClassLoader();
        thread.setContextClassLoader(classLoader);
        try {
            work.run();
        } catch (Throwable e) {
            throw WorkerFailures.withoutWorkerClasses(e);
        } finally {
            thread.setContextClassLoader(previous);
        }
    }

    /** Work that may throw. */
    @FunctionalInterface
    interface Work
    {

        void run() throws Exception;

    }

}
