package org.framefork.database.test.image.internal.schema;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import org.framefork.schema.dump.CompositeType;
import org.framefork.schema.dump.DatabaseObject;
import org.framefork.schema.dump.DependencyRenderMode;
import org.framefork.schema.dump.Domain;
import org.framefork.schema.dump.ObjectKind;
import org.framefork.schema.dump.ObjectName;
import org.framefork.schema.dump.Reference;
import org.framefork.schema.dump.RenderOptions;
import org.framefork.schema.dump.SchemaModel;
import org.framefork.schema.dump.Sequence;
import org.framefork.schema.dump.Table;
import org.framefork.schema.dump.View;
import org.jspecify.annotations.Nullable;

/**
 * What a PostgreSQL image needs beyond the shared steps: the catalog queries, the partitions of selected tables, the extensions that selected objects
 * use, the sequences that a selected table borrows from a table outside the image, and the warnings about collations that the image does not create.
 */
final class PostgresScripts
{

    private PostgresScripts()
    {
    }

    static boolean schemaExists(Connection connection, String schema) throws SQLException
    {
        try (PreparedStatement statement = connection.prepareStatement("SELECT 1 FROM pg_catalog.pg_namespace WHERE nspname = ?")) {
            statement.setString(1, schema);
            try (ResultSet rs = statement.executeQuery()) {
                return rs.next();
            }
        }
    }

    /**
     * The tables, partitioned tables, foreign tables, views and materialized views of the schema, without the ones that an extension owns, which the loader
     * leaves out. {@code information_schema.tables} would miss the materialized views.
     */
    static List<CatalogRelation> relations(Connection connection, String schema) throws SQLException
    {
        List<CatalogRelation> relations = new ArrayList<>();
        try (PreparedStatement statement = connection.prepareStatement("""
            SELECT c.relname, c.relkind
            FROM pg_catalog.pg_class c
            JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace
            WHERE n.nspname = ? AND c.relkind IN ('r', 'p', 'f', 'v', 'm')
                AND NOT EXISTS (
                    SELECT FROM pg_catalog.pg_depend d WHERE d.classid = 'pg_catalog.pg_class'::pg_catalog.regclass AND d.objid = c.oid AND d.deptype = 'e')
            """)) {
            statement.setString(1, schema);
            try (ResultSet rs = statement.executeQuery()) {
                while (rs.next()) {
                    ObjectKind kind = switch (Objects.requireNonNull(rs.getString(2), "relkind")) {
                        case "v" -> ObjectKind.VIEW;
                        case "m" -> ObjectKind.MATERIALIZED_VIEW;
                        default -> ObjectKind.TABLE;
                    };
                    relations.add(new CatalogRelation(Objects.requireNonNull(rs.getString(1), "relname"), kind));
                }
            }
        }
        return relations;
    }

    /** A partition and the table it is a partition of. */
    record Partition(ObjectName partition, ObjectName parent)
    {
    }

    /** Every partition of the database, by its direct parent. */
    static List<Partition> partitions(Connection connection) throws SQLException
    {
        List<Partition> partitions = new ArrayList<>();
        try (Statement statement = connection.createStatement(); ResultSet rs = statement.executeQuery("""
            SELECT cn.nspname, c.relname, pn.nspname, p.relname
            FROM pg_catalog.pg_inherits i
            JOIN pg_catalog.pg_class c ON c.oid = i.inhrelid
            JOIN pg_catalog.pg_namespace cn ON cn.oid = c.relnamespace
            JOIN pg_catalog.pg_class p ON p.oid = i.inhparent
            JOIN pg_catalog.pg_namespace pn ON pn.oid = p.relnamespace
            WHERE c.relispartition
            """)) {
            while (rs.next()) {
                partitions.add(new Partition(name(rs.getString(1), rs.getString(2)), name(rs.getString(3), rs.getString(4))));
            }
        }
        return partitions;
    }

    private static ObjectName name(String schema, String name)
    {
        return new ObjectName(schema, name, schema, name);
    }

    /** The default options, with {@link DependencyRenderMode#FAIL} as a second net behind {@link DependencyCheck}. */
    static RenderOptions renderOptions()
    {
        return RenderOptions.builder().dependencies(DependencyRenderMode.FAIL).build();
    }

    /** The extensions that the objects use, along {@link Reference.Reason#EXTENSION_MEMBER} edges, and that the objects do not hold. */
    static Set<ObjectName> missingExtensions(List<DatabaseObject> objects)
    {
        Set<String> present = new HashSet<>();
        objects.stream().filter(object -> object.kind() == ObjectKind.EXTENSION).forEach(object -> present.add(object.name().toString()));
        Set<ObjectName> missing = new TreeSet<>((a, b) -> a.toString().compareTo(b.toString()));
        for (DatabaseObject object : objects) {
            for (Reference reference : object.dependsOn()) {
                if (reference.reason() == Reference.Reason.EXTENSION_MEMBER && reference.kind() == ObjectKind.EXTENSION && !present.contains(reference.name().toString())
                    && !reference.name().schema().equals("pg_catalog")) {
                    missing.add(reference.name());
                }
            }
        }
        return missing;
    }

    /**
     * The model with every sequence that a table outside the model names as its serial sequence rebuilt as a free sequence. The renderer leaves such a
     * sequence out of the file, as it goes with its column, while a selected table may still take its default from it.
     */
    static SchemaModel withBorrowedSequences(SchemaModel model)
    {
        Set<String> tables = new HashSet<>();
        model.objects(Table.class).forEach(table -> tables.add(table.name().toString()));
        model.objects(View.class).forEach(view -> tables.add(view.name().toString()));
        List<DatabaseObject> objects = new ArrayList<>();
        for (DatabaseObject object : model.objects()) {
            if (object instanceof Sequence sequence && sequence.serialColumnTables().stream().anyMatch(table -> !tables.contains(table.toString()))) {
                Sequence.OwnedBy ownedBy = sequence.ownedBy();
                objects.add(new Sequence(sequence.name(), sequence.dataType(), sequence.start(), sequence.increment(), sequence.minValue(), sequence.maxValue(), sequence.cycle(),
                    List.of(), sequence.comment(), sequence.dependency(),
                    sequence.dependsOn().stream().filter(reference -> reference.reason() != Reference.Reason.OWNED_BY).toList(), sequence.cache(),
                    ownedBy != null && tables.contains(ownedBy.table().toString()) ? ownedBy : null, sequence.access(), sequence.lastValue(), sequence.called()));
            } else {
                objects.add(object);
            }
        }
        return new SchemaModel(model.dialect(), model.schemas(), objects, model.searchPath());
    }

    /**
     * A line per column, domain and attribute of a composite type whose collation is not in {@code pg_catalog}. The model holds no collations and no
     * dependency edge shows one, so the image creates none. A {@code before} file can create it; without one, PostgreSQL's own error stops the bake.
     */
    static List<String> collationWarnings(SchemaModel model)
    {
        List<String> warnings = new ArrayList<>();
        for (Table table : model.objects(Table.class)) {
            table.columns().forEach(column -> collationWarning(table.name() + "." + column.name().name(), column.collation(), warnings));
        }
        for (Domain domain : model.objects(Domain.class)) {
            collationWarning("The domain " + domain.name(), domain.collation(), warnings);
        }
        for (CompositeType type : model.objects(CompositeType.class)) {
            type.attributes().forEach(attribute -> collationWarning("The type " + type.name() + ", attribute " + attribute.name().name(), attribute.collation(), warnings));
        }
        return warnings;
    }

    private static void collationWarning(String subject, @Nullable String collation, List<String> warnings)
    {
        if (collation != null && !collation.startsWith("pg_catalog.") && !collation.startsWith("\"pg_catalog\".")) {
            warnings.add(subject + " uses the collation " + collation + ", which the image does not create. Create the collation in a before file");
        }
    }
}
