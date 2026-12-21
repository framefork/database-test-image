package org.framefork.database.test.image.manifest.internal;

import org.jspecify.annotations.Nullable;

/**
 * One JSON library, which binds a document to a type. An implementation names its library's classes, so it is loaded only once {@link JsonDocuments} has
 * found the library.
 */
interface JsonBackend
{

    /** The name tests and diagnostics use, such as {@code gson}. */
    String name();

    /**
     * @return the instance, or {@code null} when the text is JSON's {@code null}
     * @throws JsonReadException when the text is no valid JSON, or does not fit the type
     */
    <T> @Nullable T read(String json, Class<T> type);
}
