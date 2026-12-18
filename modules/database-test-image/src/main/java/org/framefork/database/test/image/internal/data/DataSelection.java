package org.framefork.database.test.image.internal.data;

import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import org.framefork.database.test.image.internal.schema.DatabaseSelection;

/**
 * The data tables of one database of an image.
 *
 * @param database the database, whose {@link DatabaseSelection#historyTables()} are exactly the tables marked as {@link DataTable#migrationHistory()}
 * @param tables the data tables in configuration order, which the data script follows
 */
public record DataSelection(DatabaseSelection database, List<DataTable> tables)
{

    public DataSelection
    {
        tables = List.copyOf(tables);
        Set<String> histories = new TreeSet<>();
        tables.stream().filter(DataTable::migrationHistory).forEach(table -> histories.add(table.name()));
        if (!histories.equals(new TreeSet<>(database.historyTables()))) {
            throw new IllegalArgumentException("The history tables of " + database.ref() + " are " + new TreeSet<>(database.historyTables())
                + ", but its data tables mark " + histories);
        }
    }

    /** The history tables of the data tables, for {@link DatabaseSelection#historyTables()}. */
    public static List<String> historyTables(List<DataTable> tables)
    {
        return tables.stream().filter(DataTable::migrationHistory).map(DataTable::name).toList();
    }
}
