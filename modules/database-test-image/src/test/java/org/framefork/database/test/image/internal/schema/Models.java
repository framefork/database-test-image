package org.framefork.database.test.image.internal.schema;

import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import org.framefork.schema.dump.Identifier;
import org.framefork.schema.dump.ObjectKind;
import org.framefork.schema.dump.ObjectName;
import org.framefork.schema.dump.Reference;
import org.framefork.schema.dump.Routine;
import org.framefork.schema.dump.Schema;
import org.framefork.schema.dump.Table;
import org.framefork.schema.dump.Trigger;
import org.framefork.schema.dump.View;
import org.jspecify.annotations.Nullable;

/** Small MySQL model objects for tests, with only what the tested code reads. */
final class Models
{

    private Models()
    {
    }

    static ObjectName name(String schema, String name)
    {
        return new ObjectName(schema, name, "`" + schema + "`", "`" + name + "`");
    }

    static Schema schema(String name, String collation, boolean dependency)
    {
        return new Schema(name(name, name), null, collation, dependency, List.of(), null, "utf8mb4");
    }

    static Table table(String schema, String name, Table.Constraint... constraints)
    {
        List<Reference> dependsOn = Arrays.stream(constraints)
            .filter(constraint -> constraint.referencedTable() != null)
            .map(constraint -> new Reference(ObjectKind.TABLE, Objects.requireNonNull(constraint.referencedTable()), List.of(), Reference.Reason.FOREIGN_KEY))
            .toList();
        return new Table(name(schema, name), Table.Type.ORDINARY, false, false, null, null, null, List.of(), List.of(constraints), List.of(), List.of(), null, false, dependsOn,
            null, null, List.of(), null, List.of(), null, false, false, List.of());
    }

    static Table.Constraint foreignKey(String constraintName, String schema, String table)
    {
        return new Table.Constraint(new Identifier(constraintName, "`" + constraintName + "`"), Table.ConstraintType.FOREIGN_KEY, "FOREIGN KEY ...", name(schema, table), null,
            null, 0, false, true, true, false, List.of(), List.of(), List.of());
    }

    static View view(String schema, String name, @Nullable String definer, Reference... dependsOn)
    {
        return new View(name(schema, name), false, List.of(), "select 1", List.of(), null, false, List.of(dependsOn), null, definer, List.of(), null, null);
    }

    static Routine function(String schema, String name, @Nullable String definer)
    {
        return new Routine(name(schema, name), Routine.Type.FUNCTION, List.of(), null, false, null, null, 0, null, "RETURN 1", null, null, null, null, false, List.of(), "SQL",
            null, null, definer);
    }

    static Trigger trigger(String schema, String name, String table, @Nullable String definer)
    {
        return new Trigger(name(schema, name), name(schema, table), "CREATE TRIGGER ...", Trigger.FiringState.ENABLED, false, null, false,
            List.of(new Reference(ObjectKind.TABLE, name(schema, table), List.of(), Reference.Reason.TRIGGER_TABLE)), null, null, definer, null);
    }

    static Reference uses(ObjectKind kind, String schema, String name)
    {
        return new Reference(kind, name(schema, name), List.of(), kind == ObjectKind.FUNCTION ? Reference.Reason.ROUTINE_USAGE : Reference.Reason.RELATION_USAGE);
    }
}
