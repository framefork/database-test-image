package org.framefork.database.test.image.internal.archive;

import java.nio.file.Path;
import java.util.List;

/**
 * Moves the versioned SQL migrations of {@code source} that are older than {@code olderThan} and that every history of {@code histories} applied into
 * {@code target}.
 *
 * @param histories the names of the history tables that must have applied a migration, as keys of the histories the planner gets; at least one
 */
public record ArchiveRule(Path source, Path target, OlderThan olderThan, List<String> histories)
{

    public ArchiveRule
    {
        histories = List.copyOf(histories);
        if (histories.isEmpty()) {
            throw new IllegalArgumentException("An archive rule needs at least one history that must have applied the migrations");
        }
    }
}
