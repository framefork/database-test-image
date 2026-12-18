package org.framefork.database.test.image;

import java.io.Serial;
import java.util.List;
import org.jspecify.annotations.Nullable;

/** A run failed. The message holds one line per problem, and nothing that a build tool needs to add to be understood. */
public final class TestImageException extends RuntimeException
{

    @Serial
    private static final long serialVersionUID = 1L;

    private final List<String> problems;

    public TestImageException(List<String> problems)
    {
        this(problems, null);
    }

    public TestImageException(List<String> problems, @Nullable Throwable cause)
    {
        super(String.join("\n", problems), cause);
        if (problems.isEmpty()) {
            throw new IllegalArgumentException("A failure needs at least one problem");
        }
        this.problems = List.copyOf(problems);
    }

    /** The problems, one line each, as the message lists them. */
    public List<String> problems()
    {
        return problems;
    }
}
