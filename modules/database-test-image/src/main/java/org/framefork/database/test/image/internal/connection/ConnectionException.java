package org.framefork.database.test.image.internal.connection;

import java.io.Serial;

/** A connection cannot be opened or pinned. The message names the connection and never holds its password. */
public final class ConnectionException extends RuntimeException
{

    @Serial
    private static final long serialVersionUID = 1L;

    public ConnectionException(String message)
    {
        super(message);
    }

    public ConnectionException(String message, Throwable cause)
    {
        super(message, cause);
    }
}
