package org.framefork.database.test.image.manifest;

import java.io.Serial;
import java.io.Serializable;
import java.util.List;

/**
 * One database entry of the image. The table names are bare, without the schema.
 *
 * @param name the name of the entry in the configuration, which does not depend on the connection
 * @param schemaName the MySQL database or the PostgreSQL schema, the same in production and in the image
 * @param dataTables the data tables whose rows the image holds, without the migration histories, unmodifiable
 * @param historyTables the migration history tables, unmodifiable
 */
public record Database(String name, String schemaName, List<String> dataTables, List<String> historyTables) implements Serializable
{

    @Serial
    private static final long serialVersionUID = 1L;

    /** @throws ManifestException when a component is missing, or a list holds a {@code null} */
    public Database
    {
        Required.value(name, "databases[].name");
        Required.value(schemaName, "databases[].schemaName");
        dataTables = Required.list(dataTables, "databases[].dataTables");
        historyTables = Required.list(historyTables, "databases[].historyTables");
    }
}
