package org.framefork.database.test.image.gradle;

import java.util.ArrayList;
import java.util.List;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.provider.Property;
import org.jspecify.annotations.Nullable;

/**
 * One {@code rule { }}: moves the versioned migrations of {@link #getSource()} that are older than {@link #getOlderThan()} and applied on every production
 * history into {@link #getTarget()}.
 */
public abstract class ArchiveRuleSpec
{

    private @Nullable History history;
    private final List<AppliedOn> appliedOn = new ArrayList<>();

    public abstract DirectoryProperty getSource();

    public abstract DirectoryProperty getTarget();

    /** {@code <number> <unit>}, with the unit day, week, month or year, such as {@code 3 months}. */
    public abstract Property<String> getOlderThan();

    /** The history table of the image whose table each production history is read from; optional when the image marks exactly one. */
    public void history(String database, String table)
    {
        this.history = new History(database, table);
    }

    /**
     * A production history that must have applied a migration before it moves. Naming any replaces the default, which is the image's own history.
     *
     * @param connection the name of a connection; the schema and the table are those of the rule's history
     */
    public void appliedOn(String connection)
    {
        appliedOn.add(new AppliedOn(connection, null, null));
    }

    /** @param schema the MySQL database or PostgreSQL schema of the history on that connection */
    public void appliedOn(String connection, String schema)
    {
        appliedOn.add(new AppliedOn(connection, schema, null));
    }

    public void appliedOn(String connection, String schema, String table)
    {
        appliedOn.add(new AppliedOn(connection, schema, table));
    }

    @Nullable History history()
    {
        return history;
    }

    List<AppliedOn> appliedOn()
    {
        return List.copyOf(appliedOn);
    }

    record History(String database, String table)
    {
    }

    record AppliedOn(String connection, @Nullable String schema, @Nullable String table)
    {
    }
}
