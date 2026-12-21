package org.framefork.database.test.image.manifest;

import java.util.List;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/** The checks of the records' constructors, which a JSON library calls with {@code null} for a field the manifest lacks. */
final class Required
{

    private Required()
    {
    }

    static <T> T value(@Nullable T value, String field)
    {
        if (value == null) {
            throw new ManifestException(field + " is missing");
        }
        return value;
    }

    static <T> List<T> list(@Nullable List<T> values, String field)
    {
        if (values == null) {
            throw new ManifestException(field + " is missing");
        }
        // contains(null) throws on an immutable list.
        if (values.stream().anyMatch(Objects::isNull)) {
            throw new ManifestException(field + " holds a null");
        }
        return List.copyOf(values);
    }
}
