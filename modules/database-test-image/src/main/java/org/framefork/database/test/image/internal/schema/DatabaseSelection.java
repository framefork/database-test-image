package org.framefork.database.test.image.internal.schema;

import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import org.framefork.schema.dump.ObjectKind;

/**
 * One MySQL database or PostgreSQL schema of an image, and which of its objects go into the image.
 *
 * <p>The includes select tables and views, by literal names or {@link Glob globs}. The triggers of the selected tables and every other object of the
 * schema come along, unless an exclude matches their own name or the kinds leave them out. A literal include wins over the excludes; a glob include loses to them. Every include must match a table or view.
 *
 * @param connection the name of the connection to read from
 * @param schemaName the MySQL database or PostgreSQL schema
 * @param includes literal names or globs of tables and views, at least one
 * @param excludes globs of names to leave out, of any kind, triggers included
 * @param kinds the kinds of objects to copy; the schema itself is always copied
 * @param historyTables tables that are always selected and must exist, such as Flyway's history
 */
public record DatabaseSelection(String connection, String schemaName, List<String> includes, List<String> excludes, Set<ObjectKind> kinds, List<String> historyTables)
{

    /** Every kind but {@link ObjectKind#EVENT}: the server that loads the image does not turn the event scheduler off. */
    public static final Set<ObjectKind> DEFAULT_KINDS = Set.copyOf(EnumSet.complementOf(EnumSet.of(ObjectKind.EVENT)));

    public DatabaseSelection
    {
        includes = List.copyOf(includes);
        excludes = List.copyOf(excludes);
        kinds = Set.copyOf(kinds);
        historyTables = List.copyOf(historyTables);
        if (includes.isEmpty()) {
            throw new IllegalArgumentException("The selection of " + connection + "." + schemaName + " needs at least one include");
        }
    }

    /** {@code <connection>.<schema>}, which messages use. */
    public String ref()
    {
        return connection + "." + schemaName;
    }

    /**
     * Whether the selection holds a table of this name, judged by the name alone, as far as a check without the catalog can tell: a literal include names
     * it, or a glob include matches it and no exclude does. The kinds are not considered, because only the catalog knows the table's kind.
     */
    public boolean selectsByName(String table)
    {
        if (historyTables.contains(table) || includes.contains(table)) {
            return true;
        }
        return includes.stream().map(Glob::of).anyMatch(glob -> glob.matches(table)) && excludes.stream().map(Glob::of).noneMatch(glob -> glob.matches(table));
    }
}
