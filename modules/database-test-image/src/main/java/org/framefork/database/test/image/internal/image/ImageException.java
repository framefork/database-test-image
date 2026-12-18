package org.framefork.database.test.image.internal.image;

import java.io.Serial;
import java.util.List;

/** The working directory cannot be written, or the image cannot be built. Each problem is one line. */
public final class ImageException extends RuntimeException
{

    @Serial
    private static final long serialVersionUID = 1L;

    private final List<String> problems;

    public ImageException(List<String> problems)
    {
        super(String.join("\n", problems));
        this.problems = List.copyOf(problems);
    }

    public ImageException(String problem)
    {
        this(List.of(problem));
    }

    public ImageException(String problem, Throwable cause)
    {
        super(problem, cause);
        this.problems = List.of(problem);
    }

    public List<String> problems()
    {
        return problems;
    }
}
