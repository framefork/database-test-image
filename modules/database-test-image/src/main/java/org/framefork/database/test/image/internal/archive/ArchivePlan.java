package org.framefork.database.test.image.internal.archive;

import java.nio.file.Path;
import java.util.List;

/**
 * The moves of one archiving run, in the order to make them. A file that two chained rules move appears twice: from the source of the first rule into its
 * target, then from there into the target of the second rule.
 */
public record ArchivePlan(List<Move> moves)
{

    public ArchivePlan
    {
        moves = List.copyOf(moves);
    }

    public boolean isEmpty()
    {
        return moves.isEmpty();
    }

    /** One file to move. A migration's {@code .sql.conf} file is a move of its own, right after the migration's. */
    public record Move(Path from, Path to)
    {
    }
}
