package org.framefork.database.test.image.internal.schema;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import org.framefork.schema.dump.DatabaseObject;
import org.framefork.schema.dump.Dialect;
import org.framefork.schema.dump.ObjectName;
import org.framefork.schema.dump.Reference;
import org.framefork.schema.dump.SchemaModel;
import org.framefork.schema.dump.Table;

/**
 * Finds the objects that the selected ones need and the image would not hold, along every edge of {@link DatabaseObject#dependsOn()}.
 *
 * <p>The renderer's own check follows only a few kinds of edges, and a file that passes it can still fail to load, such as a PostgreSQL view over a table
 * that is not selected. So this check runs on the merged model of the whole image, before the split into the schema file and the trigger file, whose
 * triggers point to tables of the other file.
 */
final class DependencyCheck
{

    /** Schemas that every server has, so their objects are never missing. */
    private static final Set<String> MYSQL_SYSTEM_SCHEMAS = Set.of("mysql", "sys", "information_schema", "performance_schema");

    private static final Set<String> POSTGRES_SYSTEM_SCHEMAS = Set.of("pg_catalog", "information_schema");

    private DependencyCheck()
    {
    }

    /**
     * @param missing one line per missing edge, {@code <object> -> <target>}, sorted
     * @param warnings one line per MySQL foreign key to a table that the image does not hold: the file loads, but an insert with a value in its columns fails
     */
    record Report(List<String> missing, List<String> warnings)
    {

        Report
        {
            missing = List.copyOf(missing);
            warnings = List.copyOf(warnings);
        }
    }

    static Report check(SchemaModel model)
    {
        Dialect dialect = model.dialect();
        Set<ObjectKey> present = new HashSet<>();
        for (DatabaseObject object : model.objects()) {
            present.add(ObjectKey.of(dialect, object));
        }

        Set<String> missing = new TreeSet<>();
        Set<String> warnings = new TreeSet<>();
        for (DatabaseObject object : model.objects()) {
            for (Reference reference : object.dependsOn()) {
                if (ignored(dialect, reference) || present.contains(ObjectKey.of(dialect, reference))) {
                    continue;
                }
                missing.add(object.name() + " -> " + reference.name());
            }
            if (dialect == Dialect.MYSQL && object instanceof Table table) {
                for (Table.Constraint constraint : table.constraints()) {
                    ObjectName referenced = constraint.referencedTable();
                    if (constraint.type() != Table.ConstraintType.FOREIGN_KEY || referenced == null || systemSchema(dialect, referenced.schema())
                        || present.contains(new ObjectKey("RELATION", referenced.schema(), referenced.name(), null, List.of()))) {
                        continue;
                    }
                    warnings.add(table.name() + ": the foreign key " + constraint.name().name() + " references " + referenced + ", which the image does not hold."
                        + " The image builds, but inserting a row whose key columns are not null fails");
                }
            }
        }
        return new Report(List.copyOf(missing), List.copyOf(warnings));
    }

    private static boolean ignored(Dialect dialect, Reference reference)
    {
        return switch (reference.reason()) {
            // The renderer leaves out the ownership of a sequence by a table that the file does not hold.
            case OWNED_BY -> true;
            // A MySQL foreign key loads without its table; the constraint loop warns about it.
            case FOREIGN_KEY -> dialect == Dialect.MYSQL || systemSchema(dialect, reference.name().schema());
            default -> systemSchema(dialect, reference.name().schema());
        };
    }

    private static boolean systemSchema(Dialect dialect, String schema)
    {
        return (dialect == Dialect.MYSQL ? MYSQL_SYSTEM_SCHEMAS : POSTGRES_SYSTEM_SCHEMAS).contains(schema);
    }
}
