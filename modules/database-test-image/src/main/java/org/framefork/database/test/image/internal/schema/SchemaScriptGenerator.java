package org.framefork.database.test.image.internal.schema;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import org.framefork.database.test.image.internal.connection.Engine;
import org.framefork.schema.dump.DatabaseObject;
import org.framefork.schema.dump.DependencyLoadMode;
import org.framefork.schema.dump.Dialect;
import org.framefork.schema.dump.GeneratedInvisiblePrimaryKeyMode;
import org.framefork.schema.dump.LoadOptions;
import org.framefork.schema.dump.LoadWarning;
import org.framefork.schema.dump.ObjectKind;
import org.framefork.schema.dump.ObjectName;
import org.framefork.schema.dump.RenderOptions;
import org.framefork.schema.dump.Rule;
import org.framefork.schema.dump.SchemaLoader;
import org.framefork.schema.dump.SchemaModel;
import org.framefork.schema.dump.SchemaRenderException;
import org.framefork.schema.dump.SchemaRenderer;
import org.framefork.schema.dump.Trigger;
import org.framefork.schema.dump.UnreadableDefinitionsException;

/**
 * Reads the selected objects of every database of an image and writes them as two scripts: the schema, and the triggers that load after the data rows.
 *
 * <ol>
 *   <li>The catalog of each database turns the includes and excludes into exact names of tables and views. Every problem of every database is reported
 *     together.</li>
 *   <li>Two loads per database, without the objects that the selected ones need: the tables and views by exact name, with their triggers, then every other
 *     object of the schema that the excludes and kinds leave in. The includes are names of tables and views, so they must not filter the routines.</li>
 *   <li>All models merge into one, and {@link DependencyCheck} fails on every object the image would miss.</li>
 *   <li>The triggers and rules go into the second script. The schema objects stay out of it, so an image without triggers has no second script.</li>
 * </ol>
 */
public final class SchemaScriptGenerator
{

    /** The kinds of the load by exact name: relations and what follows them. */
    private static final Set<ObjectKind> RELATION_KINDS = EnumSet.of(ObjectKind.TABLE, ObjectKind.VIEW, ObjectKind.MATERIALIZED_VIEW, ObjectKind.TRIGGER, ObjectKind.RULE,
        ObjectKind.FOREIGN_SERVER, ObjectKind.FOREIGN_DATA_WRAPPER);

    /** The kinds of the load of the rest of the schema. */
    private static final Set<ObjectKind> OTHER_KINDS = EnumSet.of(ObjectKind.TYPE, ObjectKind.DOMAIN, ObjectKind.SEQUENCE, ObjectKind.FUNCTION, ObjectKind.PROCEDURE,
        ObjectKind.EXTENSION, ObjectKind.EVENT);

    private static final Predicate<DatabaseObject> SECOND_SCRIPT = object -> object instanceof Trigger || object instanceof Rule;

    private SchemaScriptGenerator()
    {
    }

    /**
     * @param connections the open, pinned connections by name; each connection of the request must be among them
     * @throws SchemaScriptException with one line per problem: a database that does not exist, a pattern without a match, a missing history table, an object
     *     two databases hold, or an object that a selected one needs and the image would not hold
     */
    public static SchemaScripts generate(SchemaScriptRequest request, Map<String, Connection> connections, BuildLog log)
    {
        boolean mysql = request.engine() == Engine.MYSQL;
        Dialect dialect = mysql ? Dialect.MYSQL : Dialect.POSTGRESQL;

        if (mysql) {
            checkPrivileges(request, connections, log);
        }
        List<ResolvedSelection> selections = resolve(request, connections, log);

        List<ModelMerger.SourcedModel> models = new ArrayList<>();
        List<String> problems = new ArrayList<>();
        Set<String> warned = new HashSet<>();
        for (ResolvedSelection selection : selections) {
            Consumer<LoadWarning> warnings = loadWarnings(selection.database().connection(), log, warned);
            models.addAll(load(request.engine(), selection, connection(connections, selection.database()), warnings, problems, log));
        }
        if (!problems.isEmpty()) {
            throw new SchemaScriptException(problems);
        }
        SchemaModel model = ModelMerger.merge(dialect, models);
        if (!mysql) {
            PostgresScripts.collationWarnings(model).forEach(log::warn);
        }

        DependencyCheck.Report report = DependencyCheck.check(model);
        if (!report.missing().isEmpty()) {
            List<String> lines = new ArrayList<>();
            lines.add("The selected objects need objects that the image would not hold:");
            lines.addAll(report.missing());
            lines.add("Include the objects on the right in the selection, or exclude the objects on the left.");
            throw new SchemaScriptException(lines);
        }
        report.warnings().forEach(log::warn);

        RenderOptions options = mysql ? MySqlScripts.renderOptions(request.definers(), request.credentialsUser()) : PostgresScripts.renderOptions();
        String header = ScriptHeader.of(request.engine(), request.databases());
        String schema = render(new SchemaModel(model.dialect(), model.schemas(), model.objects().stream().filter(SECOND_SCRIPT.negate()).toList(), model.searchPath()), options);
        String triggers = render(new SchemaModel(model.dialect(), model.schemas(), model.objects().stream().filter(SECOND_SCRIPT).toList(), model.searchPath()), options);
        return new SchemaScripts(
            header + (mysql ? MySqlScripts.preparation(model, request.databases(), request.credentialsUser(), request.definers()) : "") + schema,
            triggers.isEmpty() ? null : header + triggers,
            model,
            selections);
    }

    private static void checkPrivileges(SchemaScriptRequest request, Map<String, Connection> connections, BuildLog log)
    {
        Map<String, List<DatabaseSelection>> byConnection = new LinkedHashMap<>();
        for (DatabaseSelection database : request.databases()) {
            byConnection.computeIfAbsent(database.connection(), name -> new ArrayList<>()).add(database);
        }
        List<String> problems = new ArrayList<>();
        byConnection.forEach((name, databases) -> {
            MySqlScripts.PrivilegeCheck check = MySqlScripts.privileges(connection(connections, databases.getFirst()), name, databases);
            check.warnings().forEach(log::warn);
            problems.addAll(check.problems());
        });
        if (!problems.isEmpty()) {
            throw new SchemaScriptException(problems);
        }
    }

    private static List<ResolvedSelection> resolve(SchemaScriptRequest request, Map<String, Connection> connections, BuildLog log)
    {
        List<String> problems = new ArrayList<>();
        List<ResolvedSelection> selections = new ArrayList<>();
        Set<String> refs = new HashSet<>();
        Map<String, String> refsBySchema = new HashMap<>();
        Map<String, List<PostgresScripts.Partition>> partitionsByConnection = new HashMap<>();
        List<CrossSchemaPartition> crossSchemaPartitions = new ArrayList<>();
        String what = request.engine() == Engine.MYSQL ? "database" : "schema";
        for (DatabaseSelection database : request.databases()) {
            if (!refs.add(database.ref())) {
                problems.add(database.ref() + " is in the image twice");
                continue;
            }
            String sameName = refsBySchema.putIfAbsent(database.schemaName(), database.ref());
            if (sameName != null && request.engine() == Engine.MYSQL) {
                problems.add(sameName + " and " + database.ref() + " both name the database " + database.schemaName()
                    + ". The image keeps the production names and cannot rename a database, so it can hold only one of them");
                continue;
            }
            Connection connection = connection(connections, database);
            List<CatalogRelation> catalog;
            ResolvedSelection selection;
            try {
                boolean exists = request.engine() == Engine.MYSQL
                    ? MySqlScripts.schemaExists(connection, database.schemaName())
                    : PostgresScripts.schemaExists(connection, database.schemaName());
                if (!exists) {
                    problems.add("The " + what + " " + database.schemaName() + " does not exist on the connection " + database.connection() + ", or its user cannot see it");
                    continue;
                }
                catalog = request.engine() == Engine.MYSQL
                    ? MySqlScripts.relations(connection, database.schemaName())
                    : PostgresScripts.relations(connection, database.schemaName());
                ResolvedSelection resolved = SelectionResolver.resolve(database, catalog, problems);
                if (request.engine() == Engine.POSTGRESQL) {
                    List<PostgresScripts.Partition> partitions = partitionsByConnection.get(database.connection());
                    if (partitions == null) {
                        partitions = PostgresScripts.partitions(connection);
                        partitionsByConnection.put(database.connection(), partitions);
                    }
                    resolved = withPartitions(resolved, partitions, crossSchemaPartitions);
                }
                selection = resolved;
            } catch (SQLException e) {
                throw new SchemaScriptException(database.ref() + ": cannot read the tables and views: " + e.getMessage(), e);
            }
            for (String name : selection.excluded()) {
                log.info(database.ref() + ": excluding " + name);
            }
            log.info(database.ref() + ": " + selection.tables().size() + " tables, " + selection.views().size() + " views");
            selections.add(selection);
        }
        Set<String> selected = new HashSet<>();
        for (ResolvedSelection selection : selections) {
            selection.selected().forEach(relation -> selected.add(selection.database().connection() + "\u0000" + selection.database().schemaName() + "." + relation.name()));
        }
        for (CrossSchemaPartition cross : crossSchemaPartitions) {
            if (!selected.contains(cross.ref().connection() + "\u0000" + cross.partition().partition())) {
                problems.add(cross.ref().ref() + ": the partition " + cross.partition().partition() + " of the selected table " + cross.partition().parent()
                    + " is in another schema. Select it in an entry of that schema, or the table refuses the rows of its range");
            }
        }
        if (!problems.isEmpty()) {
            throw new SchemaScriptException(problems);
        }
        return selections;
    }

    /** A partition of a selected table that lives in another schema than its table. */
    private record CrossSchemaPartition(DatabaseSelection ref, PostgresScripts.Partition partition)
    {
    }

    /**
     * The selection with the partitions of its selected tables, and theirs, as a partitioned table without its partitions refuses every row. A partition
     * that an exclude matches stays out. A partition in another schema is collected, to be checked against the other entries.
     */
    private static ResolvedSelection withPartitions(ResolvedSelection selection, List<PostgresScripts.Partition> partitions, List<CrossSchemaPartition> crossSchema)
    {
        DatabaseSelection database = selection.database();
        String schema = database.schemaName();
        List<Glob> excludes = database.excludes().stream().map(Glob::of).toList();
        TreeMap<String, CatalogRelation> selected = new TreeMap<>();
        selection.selected().forEach(relation -> selected.put(relation.name(), relation));
        Set<String> excluded = new TreeSet<>(selection.excluded());
        ArrayDeque<String> parents = new ArrayDeque<>(selection.tables());
        while (!parents.isEmpty()) {
            String parent = parents.remove();
            for (PostgresScripts.Partition partition : partitions) {
                if (!partition.parent().is(schema, parent)) {
                    continue;
                }
                String name = partition.partition().name();
                if (!partition.partition().schema().equals(schema)) {
                    crossSchema.add(new CrossSchemaPartition(database, partition));
                } else if (excludes.stream().anyMatch(exclude -> exclude.matches(name))) {
                    excluded.add(name);
                    selected.remove(name);
                } else if (selected.putIfAbsent(name, new CatalogRelation(name, ObjectKind.TABLE)) == null) {
                    parents.add(name);
                    excluded.remove(name);
                }
            }
        }
        return new ResolvedSelection(database, List.copyOf(selected.values()), List.copyOf(excluded));
    }

    /**
     * The two loads of one database. The first one selects the resolved tables and views by exact name, and their triggers follow them; the excludes then
     * drop triggers and rules by their own names. The second one has no includes, so it reads every routine and other object of the schema, and the
     * excludes, which are globs of names, apply to all of them.
     *
     * @param problems receives a line per selected table or view that the load did not return
     */
    private static List<ModelMerger.SourcedModel> load(Engine engine, ResolvedSelection selection, Connection connection, Consumer<LoadWarning> warnings,
        List<String> problems, BuildLog log)
    {
        DatabaseSelection database = selection.database();
        String schema = database.schemaName();
        String prefix = Pattern.quote(schema) + "\\.";
        List<ModelMerger.SourcedModel> models = new ArrayList<>();
        try {
            if (!selection.selected().isEmpty()) {
                Set<ObjectKind> kinds = EnumSet.noneOf(ObjectKind.class);
                RELATION_KINDS.stream().filter(database.kinds()::contains).forEach(kinds::add);
                if (!selection.tables().isEmpty()) {
                    // A history table is selected even when the kinds leave out tables.
                    kinds.add(ObjectKind.TABLE);
                }
                LoadOptions relations = loadOptions(schema, warnings)
                    .includes(selection.selected().stream().map(relation -> prefix + Pattern.quote(relation.name())).toList())
                    .kinds(kinds)
                    .build();
                SchemaModel model = withoutExcludedTriggers(SchemaLoader.load(connection, relations), database, log);
                Set<String> loaded = new HashSet<>();
                model.objects().stream().filter(object -> object.name().schema().equals(schema)).forEach(object -> loaded.add(object.name().name()));
                for (CatalogRelation relation : selection.selected()) {
                    if (!loaded.contains(relation.name())) {
                        problems.add(database.ref() + ": the catalog lists the " + SelectionResolver.kindName(relation.kind()) + " " + relation.name()
                            + ", but loading its definition returned nothing");
                    }
                }
                models.add(new ModelMerger.SourcedModel(database.ref(), model));
            }

            Set<ObjectKind> kinds = EnumSet.of(ObjectKind.SCHEMA);
            OTHER_KINDS.stream().filter(database.kinds()::contains).forEach(kinds::add);
            LoadOptions rest = loadOptions(schema, warnings)
                .excludes(database.excludes().stream().map(exclude -> prefix + Glob.regex(exclude)).toList())
                .kinds(kinds)
                .build();
            models.add(new ModelMerger.SourcedModel(database.ref(), SchemaLoader.load(connection, rest)));
            if (engine == Engine.POSTGRESQL && database.kinds().contains(ObjectKind.EXTENSION)) {
                models.addAll(usedExtensions(database, connection, warnings, models));
            }
        } catch (SQLException e) {
            throw new SchemaScriptException(database.ref() + ": cannot load the schema: " + loadFailure(e), e);
        }
        List<DatabaseObject> objects = models.stream().flatMap(sourced -> sourced.model().objects().stream()).filter(object -> object.name().schema().equals(schema)).toList();
        log.info(database.ref() + ": " + count(objects, ObjectKind.FUNCTION) + " functions, " + count(objects, ObjectKind.PROCEDURE) + " procedures, "
            + count(objects, ObjectKind.TRIGGER) + " triggers");
        return models;
    }

    /**
     * The options that every load shares. The loads leave out the objects that the selected ones need, and {@link DependencyCheck} reports those the
     * image would miss. A MySQL table keeps the primary key that the server generated for it, {@code my_row_id}, also when the session hides it: the
     * image's table then has the key as production's has, and the rows of a data table are ordered by it.
     */
    private static LoadOptions.Builder loadOptions(String schema, Consumer<LoadWarning> warnings)
    {
        return LoadOptions.builder()
            .schemas(schema)
            .dependencies(DependencyLoadMode.IGNORE)
            .generatedInvisiblePrimaryKeys(GeneratedInvisiblePrimaryKeyMode.SHOW)
            .warnings(warnings);
    }

    /**
     * Sends the warnings of schema-dump's loads to the build log, each with its connection. A warning about the user's privileges repeats in every load of
     * the connection that meets it, so the log gets each line once.
     *
     * @param warned the lines already logged, shared by every load of the build
     */
    private static Consumer<LoadWarning> loadWarnings(String connectionName, BuildLog log, Set<String> warned)
    {
        return warning -> {
            String line = "Connection " + connectionName + ": " + warning.message();
            if (warned.add(line)) {
                log.warn(line);
            }
        };
    }

    private static long count(List<DatabaseObject> objects, ObjectKind kind)
    {
        return objects.stream().filter(object -> object.kind() == kind).count();
    }

    /**
     * The message of a failed load. For definitions the user may not read, schema-dump advises its own option, which this library does not offer, so the
     * message names the ways out that the configuration has.
     */
    static String loadFailure(SQLException e)
    {
        if (!(e instanceof UnreadableDefinitionsException unreadable) || unreadable.unreadableDefinitions().isEmpty()) {
            return String.valueOf(e.getMessage());
        }
        List<String> objects = new ArrayList<>();
        for (UnreadableDefinitionsException.UnreadableDefinition definition : unreadable.unreadableDefinitions()) {
            List<String> privileges = definition.missingPrivileges();
            objects.add("the " + SelectionResolver.kindName(definition.kind()) + " " + definition.name() + (privileges.isEmpty() ? "" : " (" + String.join(", ", privileges) + ")"));
        }
        return "MySQL does not show this user the definitions of " + String.join(", ", objects) + ". Grant the user the privileges in parentheses, or leave the"
            + " objects out of the image with the excludes or the kinds";
    }

    /**
     * The extensions that the loaded objects use and that are installed in a schema the image does not select, each with its schema, which the extension
     * does not create. An exclude that matches the extension's name keeps it out, and the dependency check then names what needs it.
     */
    private static List<ModelMerger.SourcedModel> usedExtensions(DatabaseSelection database, Connection connection, Consumer<LoadWarning> warnings,
        List<ModelMerger.SourcedModel> loaded)
        throws SQLException
    {
        List<DatabaseObject> objects = loaded.stream().flatMap(sourced -> sourced.model().objects().stream()).toList();
        List<Glob> excludes = database.excludes().stream().map(Glob::of).toList();
        List<ModelMerger.SourcedModel> models = new ArrayList<>();
        for (ObjectName extension : PostgresScripts.missingExtensions(objects)) {
            if (excludes.stream().anyMatch(exclude -> exclude.matches(extension.name()))) {
                continue;
            }
            LoadOptions options = loadOptions(extension.schema(), warnings)
                .includes(Pattern.quote(extension.schema()) + "\\." + Pattern.quote(extension.name()))
                .kinds(ObjectKind.SCHEMA, ObjectKind.EXTENSION)
                .build();
            models.add(new ModelMerger.SourcedModel(database.ref(), SchemaLoader.load(connection, options)));
        }
        return models;
    }

    /** The model without the triggers and rules whose names an exclude matches, each logged. */
    private static SchemaModel withoutExcludedTriggers(SchemaModel model, DatabaseSelection database, BuildLog log)
    {
        List<Glob> excludes = database.excludes().stream().map(Glob::of).toList();
        List<DatabaseObject> kept = new ArrayList<>();
        for (DatabaseObject object : model.objects()) {
            if (SECOND_SCRIPT.test(object) && excludes.stream().anyMatch(exclude -> exclude.matches(object.name().name()))) {
                log.info(database.ref() + ": excluding " + SelectionResolver.kindName(object.kind()) + " " + object.name().name());
            } else {
                kept.add(object);
            }
        }
        return new SchemaModel(model.dialect(), model.schemas(), kept, model.searchPath());
    }

    private static String render(SchemaModel model, RenderOptions options)
    {
        try {
            return SchemaRenderer.render(model, options);
        } catch (SchemaRenderException e) {
            throw new SchemaScriptException("Cannot write the schema script: " + e.getMessage(), e);
        }
    }

    private static Connection connection(Map<String, Connection> connections, DatabaseSelection database)
    {
        Connection connection = connections.get(database.connection());
        if (connection == null) {
            throw new IllegalArgumentException("No connection " + database.connection() + " was given for " + database.ref());
        }
        return connection;
    }
}
