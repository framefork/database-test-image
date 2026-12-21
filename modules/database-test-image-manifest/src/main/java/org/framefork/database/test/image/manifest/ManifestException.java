package org.framefork.database.test.image.manifest;

import java.io.Serial;
import org.jspecify.annotations.Nullable;

/** The manifest cannot be found, cannot be read, is no valid JSON, has a format version this reader does not know, or lacks a field. */
public final class ManifestException extends RuntimeException
{

    @Serial
    private static final long serialVersionUID = 1L;

    public ManifestException(String message)
    {
        super(message);
    }

    public ManifestException(String message, @Nullable Throwable cause)
    {
        super(message, cause);
    }
}
