package org.framefork.database.test.image.internal.registry;

import java.io.Serial;

/** The tags of a repository cannot be listed. The message says why, and never holds a credential. */
public final class RegistryException extends RuntimeException
{

    @Serial
    private static final long serialVersionUID = 1L;

    public RegistryException(String message)
    {
        super(message);
    }

    public RegistryException(String message, Throwable cause)
    {
        super(message, cause);
    }
}
