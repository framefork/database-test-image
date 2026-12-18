package org.framefork.database.test.image.internal.image;

import org.jspecify.annotations.Nullable;

/**
 * The scripts that the library generates for the init directory.
 *
 * @param schema {@code 10-schema.sql}
 * @param data {@code 20-data.sql}, or null without data tables
 * @param triggers {@code 30-triggers.sql}, or null without triggers and rules
 */
public record GeneratedScripts(String schema, @Nullable String data, @Nullable String triggers)
{
}
