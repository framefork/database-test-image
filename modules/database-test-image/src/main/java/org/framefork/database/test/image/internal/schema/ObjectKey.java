package org.framefork.database.test.image.internal.schema;

import java.util.List;
import org.framefork.schema.dump.DataType;
import org.framefork.schema.dump.DatabaseObject;
import org.framefork.schema.dump.Dialect;
import org.framefork.schema.dump.ObjectKind;
import org.framefork.schema.dump.Reference;
import org.framefork.schema.dump.Routine;
import org.framefork.schema.dump.Rule;
import org.framefork.schema.dump.Trigger;
import org.jspecify.annotations.Nullable;

/**
 * What an object or a reference names, as the database tells names apart. Tables, views and materialized views share one namespace, and so do types and
 * domains, so a reference that names a table finds a view of that name. A PostgreSQL routine is also told apart by its argument types, and a trigger or rule
 * by its table.
 *
 * @param namespace the kinds that share names
 * @param table the table of a trigger or rule, as {@code schema.name}, otherwise null
 */
record ObjectKey(String namespace, String schema, String name, @Nullable String table, List<DataType> argumentTypes)
{

    ObjectKey
    {
        argumentTypes = List.copyOf(argumentTypes);
    }

    static ObjectKey of(Dialect dialect, DatabaseObject object)
    {
        String table = switch (object) {
            case Trigger trigger -> trigger.table().toString();
            case Rule rule -> rule.table().toString();
            default -> null;
        };
        List<DataType> arguments = object instanceof Routine routine && dialect == Dialect.POSTGRESQL ? routine.argumentTypes() : List.of();
        return new ObjectKey(namespace(object.kind()), object.name().schema(), object.name().name(), table, arguments);
    }

    static ObjectKey of(Dialect dialect, Reference reference)
    {
        List<DataType> arguments = dialect == Dialect.POSTGRESQL && isRoutine(reference.kind()) ? reference.argumentTypes() : List.of();
        return new ObjectKey(namespace(reference.kind()), reference.name().schema(), reference.name().name(), null, arguments);
    }

    private static boolean isRoutine(ObjectKind kind)
    {
        return kind == ObjectKind.FUNCTION || kind == ObjectKind.PROCEDURE;
    }

    private static String namespace(ObjectKind kind)
    {
        return switch (kind) {
            case TABLE, VIEW, MATERIALIZED_VIEW -> "RELATION";
            case TYPE, DOMAIN -> "TYPE";
            default -> kind.name();
        };
    }
}
