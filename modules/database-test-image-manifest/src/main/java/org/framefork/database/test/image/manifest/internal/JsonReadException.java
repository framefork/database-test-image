package org.framefork.database.test.image.manifest.internal;

import java.io.Serial;
import org.jspecify.annotations.Nullable;

/** The text is no valid JSON, or does not fit the type it is read into. The message is the JSON library's own, with the path of the field when it gives one. */
public final class JsonReadException extends RuntimeException
{

    @Serial
    private static final long serialVersionUID = 1L;

    JsonReadException(String message, @Nullable Throwable cause)
    {
        super(message, cause);
    }
}
