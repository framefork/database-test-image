package org.framefork.database.test.image.internal.archive;

import java.io.Serial;
import java.util.List;

/** Archiving cannot go on. Each problem is one line that names the file or the rule. */
public final class ArchiveException extends RuntimeException
{

    @Serial
    private static final long serialVersionUID = 1L;

    private final List<String> problems;

    public ArchiveException(List<String> problems)
    {
        super(String.join("\n", problems));
        this.problems = List.copyOf(problems);
    }

    public List<String> problems()
    {
        return problems;
    }
}
