package org.framefork.database.test.image.internal.archive;

import org.jspecify.annotations.Nullable;

/**
 * A row of a Flyway history table, with the columns that archiving needs.
 *
 * @param installedRank the order in which Flyway wrote the rows; the highest row of a version decides about it
 * @param version null for the schema row and for repeatable migrations
 * @param type {@code SQL} for an applied SQL migration; {@code DELETE} after {@code flyway repair}, {@code BASELINE}, undo rows and others never count
 * @param checksum null for rows without a script, such as a baseline
 */
public record HistoryRow(int installedRank, @Nullable String version, String type, @Nullable Integer checksum, boolean success)
{
}
