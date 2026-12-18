package org.framefork.database.test.image.gradle.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.sql.SQLException;
import org.gradle.api.GradleException;
import org.junit.jupiter.api.Test;

class WorkerFailuresTest
{

    @Test
    void anExceptionBecomesTheCauseOfAGradleExceptionWithItsMessage()
    {
        IllegalStateException failure = new IllegalStateException("broken");

        GradleException copy = WorkerFailures.withoutWorkerClasses(failure);

        assertThat(copy).isExactlyInstanceOf(GradleException.class).hasMessage("broken");
        assertThat(copy.getCause()).isExactlyInstanceOf(GradleException.class).hasMessage("java.lang.IllegalStateException: broken").hasNoCause();
        assertThat(copy.getCause().getStackTrace()).isEqualTo(failure.getStackTrace());
    }

    @Test
    void aGradleExceptionKeepsItsMessageAndGetsNoWrapper()
    {
        GradleException failure = new GradleException("set the url");

        GradleException copy = WorkerFailures.withoutWorkerClasses(failure);

        assertThat(copy).isNotSameAs(failure).isExactlyInstanceOf(GradleException.class).hasMessage("set the url").hasNoCause();
        assertThat(copy.getStackTrace()).isEqualTo(failure.getStackTrace());
    }

    @Test
    void theClassOfAGradleExceptionIsNotKept()
    {
        assertThat(WorkerFailures.withoutWorkerClasses(new OwnGradleException("own"))).isExactlyInstanceOf(GradleException.class).hasMessage("own").hasNoCause();
    }

    @Test
    void copiesEveryCauseAndSuppressedException()
    {
        Exception root = new OwnException("root");
        root.addSuppressed(new OwnException("suppressed under the root", new OwnException("its cause")));
        Exception failure = new OwnException("top", new GradleException("middle", root));
        failure.addSuppressed(new OwnException("suppressed"));

        GradleException copy = WorkerFailures.withoutWorkerClasses(failure);

        assertOnlyGradleExceptions(copy);
        String name = OwnException.class.getName();
        Throwable top = copy.getCause();
        assertThat(top).hasMessage(name + ": top");
        assertThat(top.getSuppressed()).singleElement().extracting(Throwable::getMessage).isEqualTo(name + ": suppressed");
        assertThat(top.getCause()).hasMessage("middle");
        assertThat(top.getCause().getCause()).hasMessage(name + ": root");
        assertThat(top.getCause().getCause().getStackTrace()).isEqualTo(root.getStackTrace());
        assertThat(top.getCause().getCause().getSuppressed()).singleElement().satisfies(suppressed -> {
            assertThat(suppressed).hasMessage(name + ": suppressed under the root");
            assertThat(suppressed.getCause()).hasMessage(name + ": its cause");
        });
        StringWriter printed = new StringWriter();
        copy.printStackTrace(new PrintWriter(printed, true));
        assertThat(printed.toString()).contains("Caused by: org.gradle.api.GradleException: " + name + ": root", "Suppressed: org.gradle.api.GradleException: " + name + ": suppressed under the root",
            "at " + WorkerFailuresTest.class.getName() + ".copiesEveryCauseAndSuppressedException(");
    }

    @Test
    void exceptionsOfTheJdkAreNotKeptBecauseTheyHoldOthers()
    {
        SQLException failure = new SQLException("jdbc");
        failure.setNextException(new SQLException("next", new OwnException("held")));

        assertOnlyGradleExceptions(WorkerFailures.withoutWorkerClasses(failure));
    }

    @Test
    void aCycleEnds()
    {
        OwnException first = new OwnException("first");
        OwnException second = new OwnException("second", first);
        first.initCause(second);
        first.addSuppressed(second);
        second.addSuppressed(first);

        GradleException copy = WorkerFailures.withoutWorkerClasses(first);

        assertOnlyGradleExceptions(copy);
        assertThat(copy).hasMessage("first");
        assertThat(copy.getCause().getCause()).hasMessageEndingWith(": second").hasNoCause();
        assertThat(copy.getCause().getSuppressed()).isEmpty();
    }

    @Test
    void anExceptionWithoutAMessageIsNamedByItsClass()
    {
        assertThat(WorkerFailures.withoutWorkerClasses(new IOException())).hasMessage("java.io.IOException");
        assertThat(WorkerFailures.withoutWorkerClasses(new IOException(" "))).hasMessageStartingWith("java.io.IOException");
        assertThat(WorkerFailures.withoutWorkerClasses(new GradleException())).hasMessage("org.gradle.api.GradleException").hasNoCause();
        assertThat(WorkerFailures.withoutWorkerClasses(new IOException("x", new IOException())).getCause().getCause()).hasMessage("java.io.IOException");
    }

    @Test
    void theMessageOfAnErrorNamesItsClass()
    {
        assertThat(WorkerFailures.withoutWorkerClasses(new NoClassDefFoundError("com/example/Missing"))).hasMessage("java.lang.NoClassDefFoundError: com/example/Missing");
        assertThat(WorkerFailures.withoutWorkerClasses(new OutOfMemoryError("Metaspace"))).hasMessage("java.lang.OutOfMemoryError: Metaspace");
    }

    @Test
    void anExceptionWhoseMethodsFailIsNamedByItsClass()
    {
        GradleException copy = WorkerFailures.withoutWorkerClasses(new IllegalStateException("outer", new BrokenException()));
        assertThat(copy.getCause().getCause()).hasMessage(BrokenException.class.getName()).hasNoCause();
        assertThat(copy.getCause().getCause().getSuppressed()).singleElement().extracting(Throwable::getMessage).isEqualTo("java.io.IOException: suppressed");

        assertThat(WorkerFailures.withoutWorkerClasses(new BrokenException())).hasMessage(BrokenException.class.getName());
        assertOnlyGradleExceptions(copy);
    }

    @Test
    void anExceptionWhoseMessageFailsButNotItsToStringIsNamedByThat()
    {
        OwnException failure = new OwnException("unused")
        {
            @Override
            public String getMessage()
            {
                throw new IllegalStateException("no message");
            }

            @Override
            public String toString()
            {
                return "described";
            }
        };

        assertThat(WorkerFailures.withoutWorkerClasses(failure)).hasMessage("described");
    }

    @Test
    void theWorkersCodeFailsOnlyWithCopiesAndTheContextClassLoaderIsPutBack()
    {
        ClassLoader before = Thread.currentThread().getContextClassLoader();
        ClassLoader other = new ClassLoader(before)
        {
        };
        for (Throwable failure : new Throwable[] {new OwnException("checked"), new OwnRuntimeException("unchecked"), new OwnError("error")}) {
            assertThatThrownBy(() -> Workers.withContextClassLoader(other, () -> {
                assertThat(Thread.currentThread().getContextClassLoader()).isSameAs(other);
                throwIt(failure);
            })).hasMessageEndingWith(String.valueOf(failure.getMessage())).satisfies(WorkerFailuresTest::assertOnlyGradleExceptions);
            assertThat(Thread.currentThread().getContextClassLoader()).isSameAs(before);
        }
    }

    private static void throwIt(Throwable failure) throws Exception
    {
        if (failure instanceof Error error) {
            throw error;
        }
        throw (Exception) failure;
    }

    private static void assertOnlyGradleExceptions(Throwable failure)
    {
        assertThat(failure).isExactlyInstanceOf(GradleException.class);
        if (failure.getCause() != null) {
            assertOnlyGradleExceptions(failure.getCause());
        }
        for (Throwable suppressed : failure.getSuppressed()) {
            assertOnlyGradleExceptions(suppressed);
        }
    }

    private static class OwnException extends Exception
    {

        private static final long serialVersionUID = 1L;

        OwnException(String message)
        {
            super(message);
        }

        OwnException(String message, Throwable cause)
        {
            super(message, cause);
        }

    }

    private static final class OwnRuntimeException extends RuntimeException
    {

        private static final long serialVersionUID = 1L;

        OwnRuntimeException(String message)
        {
            super(message);
        }

    }

    private static final class OwnError extends Error
    {

        private static final long serialVersionUID = 1L;

        OwnError(String message)
        {
            super(message);
        }

    }

    private static final class OwnGradleException extends GradleException
    {

        private static final long serialVersionUID = 1L;

        OwnGradleException(String message)
        {
            super(message);
        }

    }

    /** Every method that can be overridden fails. */
    private static final class BrokenException extends RuntimeException
    {

        private static final long serialVersionUID = 1L;

        BrokenException()
        {
            addSuppressed(new IOException("suppressed"));
        }

        @Override
        public String getMessage()
        {
            throw new IllegalStateException("getMessage");
        }

        @Override
        public String getLocalizedMessage()
        {
            throw new IllegalStateException("getLocalizedMessage");
        }

        @Override
        public String toString()
        {
            throw new IllegalStateException("toString");
        }

        @Override
        public synchronized Throwable getCause()
        {
            throw new IllegalStateException("getCause");
        }

        @Override
        public StackTraceElement[] getStackTrace()
        {
            throw new IllegalStateException("getStackTrace");
        }

    }

}
