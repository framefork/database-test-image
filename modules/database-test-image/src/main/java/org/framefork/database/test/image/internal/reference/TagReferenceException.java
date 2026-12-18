package org.framefork.database.test.image.internal.reference;

import java.io.Serial;
import java.util.List;

/** {@link TagReferences} cannot write the tag. Each problem is one line that names the reference or the file. */
public final class TagReferenceException extends RuntimeException
{

    @Serial
    private static final long serialVersionUID = 1L;

    private final List<String> problems;

    public TagReferenceException(List<String> problems)
    {
        super(String.join("\n", problems));
        this.problems = List.copyOf(problems);
    }

    /** One line per problem, in the order of the references. */
    public List<String> problems()
    {
        return problems;
    }
}
