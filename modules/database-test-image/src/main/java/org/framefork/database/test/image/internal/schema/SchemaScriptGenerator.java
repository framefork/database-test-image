package org.framefork.database.test.image.internal.schema;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import org.framefork.database.test.image.internal.connection.Engine;
import org.framefork.schema.dump.DatabaseObject;
import org.framefork.schema.dump.DependencyLoadMode;
import org.framefork.schema.dump.Dialect;
import org.framefork.schema.dump.LoadOptions;
import org.framefork.schema.dump.ObjectKind;
import org.framefork.schema.dump.RenderOptions;
import org.framefork.schema.dump.Rule;
import org.framefork.schema.dump.SchemaLoader;
import org.framefork.schema.dump.SchemaModel;
import org.framefork.schema.dump.SchemaRenderException;
import org.framefork.schema.dump.SchemaRenderer;
import org.framefork.schema.dump.Trigger;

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
        if (request.engine() != Engine.MYSQL) {
            throw new IllegalArgumentException("The schema scripts support MySQL only");
        }
        Dialect dialect = Dialect.MYSQL;

        checkPrivileges(request, connections, log);
        List<ResolvedSelection> selections = resolve(request, connections, log);

        List<ModelMerger.SourcedModel> models = new ArrayList<>();
        List<String> problems = new ArrayList<>();
        for (ResolvedSelection selection : selections) {
            models.addAll(load(selection, connection(connections, selection.database()), problems, log));
        }
        if (!problems.isEmpty()) {
            throw new SchemaScriptException(problems);
        }
        SchemaModel model = ModelMerger.merge(dialect, models);

        DependencyCheck.Report report = DependencyCheck.check(model);
        if (!report.missing().isEmpty()) {
            List<String> lines = new ArrayList<>();
            lines.add("The selected objects need objects that the image would not hold:");
            lines.addAll(report.missing());
            lines.add("Include the objects on the right in the selection, or exclude the objects on the left.");
            throw new SchemaScriptException(lines);
        }
        report.warnings().forEach(log::warn);

        RenderOptions options = MySqlScripts.renderOptions(request.definers(), request.credentialsUser());
        String header = ScriptHeader.of(request.engine(), request.databases());
        String schema = render(new SchemaModel(model.dialect(), model.schemas(), model.objects().stream().filter(SECOND_SCRIPT.negate()).toList(), model.searchPath()), options);
        String triggers = render(new SchemaModel(model.dialect(), model.schemas(), model.objects().stream().filter(SECOND_SCRIPT).toList(), model.searchPath()), options);
        return new SchemaScripts(
            header + MySqlScripts.preparation(model, request.databases(), request.credentialsUser(), request.definers()) + schema,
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
            try {
                if (!MySqlScripts.schemaExists(connection, database.schemaName())) {
                    problems.add("The database " + database.schemaName() + " does not exist on the connection " + database.connection() + ", or its user cannot see it");
                    continue;
                }
                catalog = MySqlScripts.relations(connection, database.schemaName());
            } catch (SQLException e) {
                throw new SchemaScriptException(database.ref() + ": cannot read the tables and views: " + e.getMessage(), e);
            }
            ResolvedSelection selection = SelectionResolver.resolve(database, catalog, problems);
            for (String name : selection.excluded()) {
                log.info(database.ref() + ": excluding " + name);
            }
            log.info(database.ref() + ": " + selection.tables().size() + " tables, " + selection.views().size() + " views");
            selections.add(selection);
        }
        if (!problems.isEmpty()) {
            throw new SchemaScriptException(problems);
        }
        return selections;
    }

    /**
     * The two loads of one database. The first one selects the resolved tables and views by exact name, and their triggers follow them; the excludes then
     * drop triggers and rules by their own names. The second one has no includes, so it reads every routine and other object of the schema, and the
     * excludes, which are globs of names, apply to all of them.
     *
     * @param problems receives a line per selected table or view that the load did not return
     */
    private static List<ModelMerger.SourcedModel> load(ResolvedSelection selection, Connection connection, List<String> problems, BuildLog log)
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
                LoadOptions relations = LoadOptions.builder()
                    .schemas(schema)
                    .includes(selection.selected().stream().map(relation -> prefix + Pattern.quote(relation.name())).toList())
                    .kinds(kinds)
                    .dependencies(DependencyLoadMode.IGNORE)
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
            LoadOptions rest = LoadOptions.builder()
                .schemas(schema)
                .excludes(database.excludes().stream().map(exclude -> prefix + Glob.regex(exclude)).toList())
                .kinds(kinds)
                .dependencies(DependencyLoadMode.IGNORE)
                .build();
            models.add(new ModelMerger.SourcedModel(database.ref(), SchemaLoader.load(connection, rest)));
        } catch (SQLException e) {
            throw new SchemaScriptException(database.ref() + ": cannot load the schema: " + loadFailure(e), e);
        }
        List<DatabaseObject> objects = models.stream().flatMap(sourced -> sourced.model().objects().stream()).filter(object -> object.name().schema().equals(schema)).toList();
        log.info(database.ref() + ": " + count(objects, ObjectKind.FUNCTION) + " functions, " + count(objects, ObjectKind.PROCEDURE) + " procedures, "
            + count(objects, ObjectKind.TRIGGER) + " triggers");
        return models;
    }

    private static long count(List<DatabaseObject> objects, ObjectKind kind)
    {
        return objects.stream().filter(object -> object.kind() == kind).count();
    }

    /**
     * The message of a failed load. schema-dump advises its own option for definitions the user may not read, which this library does not offer, so that
     * advice is replaced with the ways out that the configuration has.
     */
    static String loadFailure(SQLException e)
    {
        String message = String.valueOf(e.getMessage());
        int advice = message.indexOf(". Grant the user the privileges in parentheses");
        if (advice < 0 || !message.contains("unreadable definitions mode")) {
            return message;
        }
        return message.substring(0, advice) + ". Grant the user the privileges in parentheses, or leave the objects out of the image with the excludes or the kinds";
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
