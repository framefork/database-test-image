package org.framefork.database.test.image.internal.schema;

import java.io.Serial;
import java.util.List;

/** The schema scripts cannot be generated. Each problem is one line that names the database, the pattern or the object. */
public final class SchemaScriptException extends RuntimeException
{

    @Serial
    private static final long serialVersionUID = 1L;

    private final List<String> problems;

    public SchemaScriptException(List<String> problems)
    {
        super(String.join("\n", problems));
        this.problems = List.copyOf(problems);
    }

    public SchemaScriptException(String problem, Throwable cause)
    {
        super(problem, cause);
        this.problems = List.of(problem);
    }

    public List<String> problems()
    {
        return problems;
    }
}
