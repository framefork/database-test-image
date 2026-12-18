package org.framefork.database.test.image.internal.data;

import java.io.Serial;
import java.util.List;

/** The rows of the data tables cannot be copied. Each problem is one line that names the database and the table. */
public final class DataRowsException extends RuntimeException
{

    @Serial
    private static final long serialVersionUID = 1L;

    private final List<String> problems;

    public DataRowsException(List<String> problems)
    {
        super(String.join("\n", problems));
        this.problems = List.copyOf(problems);
    }

    public DataRowsException(String problem, Throwable cause)
    {
        super(problem, cause);
        this.problems = List.of(problem);
    }

    public List<String> problems()
    {
        return problems;
    }
}
