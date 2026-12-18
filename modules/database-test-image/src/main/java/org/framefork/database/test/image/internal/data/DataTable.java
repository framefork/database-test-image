package org.framefork.database.test.image.internal.data;

import org.jspecify.annotations.Nullable;

/**
 * A table whose production rows go into the image.
 *
 * <p>A migration history, such as Flyway's {@code flyway_schema_history}, is a data table too. It has no row cap and no size guard, takes no condition, and
 * an empty one fails the build, as the image would then make the tests run every migration from scratch.
 *
 * @param name the table in its MySQL database or PostgreSQL schema
 * @param where a condition on the table's columns, or null for every row
 * @param maxRows the most rows to copy, or null for {@link #DEFAULT_MAX_ROWS}; more rows fail the build, nothing is truncated
 * @param migrationHistory whether the table is a migration history
 */
public record DataTable(String name, @Nullable String where, @Nullable Integer maxRows, boolean migrationHistory)
{

    public static final int DEFAULT_MAX_ROWS = 1000;

    /** The highest {@link #maxRows()} a data table may set: the rows are for reference tables, not for test fixtures. */
    public static final int MAX_ROWS_LIMIT = 10_000;

    /** The highest row estimate of the catalog that a data table may have. It is fixed, so a large table cannot be copied by mistake. */
    public static final long MAX_ESTIMATED_ROWS = 100_000;

    public static DataTable rows(String name)
    {
        return new DataTable(name, null, null, false);
    }

    public static DataTable history(String name)
    {
        return new DataTable(name, null, null, true);
    }

    /** The row cap that applies; a migration history has none. */
    long effectiveMaxRows()
    {
        if (migrationHistory) {
            return Long.MAX_VALUE - 1;
        }
        return maxRows != null ? maxRows : DEFAULT_MAX_ROWS;
    }
}
