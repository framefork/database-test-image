package org.framefork.database.test.image.internal.connection;

import java.util.Objects;

/**
 * A password. Its {@link #toString()} never shows the value, so a record or a message that holds one cannot leak it by accident. Only {@link #reveal()}
 * gives the value, for the driver.
 */
public final class Secret
{

    private final String value;

    public Secret(String value)
    {
        this.value = Objects.requireNonNull(value);
    }

    public String reveal()
    {
        return value;
    }

    @Override
    public String toString()
    {
        return "****";
    }
}
