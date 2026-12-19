package org.framefork.database.test.image.internal.data;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import org.framefork.database.test.image.internal.connection.Engine;
import org.framefork.database.test.image.internal.schema.BuildLog;
import org.framefork.database.test.image.internal.schema.DatabaseSelection;
import org.framefork.database.test.image.internal.schema.ResolvedSelection;
import org.framefork.database.test.image.internal.schema.SchemaScripts;
import org.framefork.database.test.image.internal.schema.ScriptHeader;
import org.framefork.schema.dump.Column;
import org.framefork.schema.dump.Extension;
import org.framefork.schema.dump.ObjectName;
import org.framefork.schema.dump.Table;
import org.jspecify.annotations.Nullable;

/**
 * Copies the rows of the data tables, migration histories included, into the data script of an image.
 *
 * <p>Every check runs before the first row is read, so a build that fails reads no production rows: the configuration, then the tables in the model and
 * their primary keys, then the catalog's row estimates. The rows of a table are ordered by its primary key, so the same production data always gives the
 * same script and the same image tag.
 *
 * <p>The data script loads before the triggers and PostgreSQL rules exist, so the rows fire none of them.
 */
public final class DataRowsGenerator
{

    /** A new {@code INSERT} starts once a statement holds this many characters, so no statement exceeds the client's and server's packet limits. */
    static final int STATEMENT_CHARACTERS = 1 << 20;

    private DataRowsGenerator()
    {
    }

    /**
     * The problems of the data tables that the configuration alone shows: a table named twice, a migration history with a condition or a row cap, a row
     * cap out of range, and a condition that {@link WhereCondition} refuses. One line per problem.
     */
    public static List<String> configurationProblems(Engine engine, List<DataSelection> data)
    {
        List<String> problems = new ArrayList<>();
        for (DataSelection selection : data) {
            String ref = selection.database().ref();
            Set<String> names = new HashSet<>();
            for (DataTable table : selection.tables()) {
                if (!names.add(table.name())) {
                    problems.add(ref + ": the data table " + table.name() + " is configured twice");
                    continue;
                }
                Integer maxRows = table.maxRows();
                String where = table.where();
                if (table.migrationHistory()) {
                    if (where != null) {
                        problems.add(ref + ": the history table " + table.name() + " has a where; a history is always copied whole");
                    }
                    if (maxRows != null) {
                        problems.add(ref + ": the history table " + table.name() + " has maxRows; a history is always copied whole");
                    }
                    continue;
                }
                if (maxRows != null && (maxRows < 1 || maxRows > DataTable.MAX_ROWS_LIMIT)) {
                    problems.add(ref + ": maxRows of the data table " + table.name() + " is " + maxRows + "; it must be from 1 to " + DataTable.MAX_ROWS_LIMIT);
                }
                if (where != null) {
                    problems.addAll(WhereCondition.problems(engine, ref + ": the where of the data table " + table.name(), where));
                }
            }
        }
        return problems;
    }

    /**
     * The data script, or null when the image has no data tables.
     *
     * @param data the data tables of each database, in configuration order; each database must be one of the scripts' selections
     * @param scripts the schema scripts of the same image, whose model and selections the data tables must be in
     * @param connections the open, pinned connections by name
     * @throws DataRowsException with one line per problem
     */
    public static @Nullable String generate(Engine engine, List<DataSelection> data, SchemaScripts scripts, Map<String, Connection> connections, BuildLog log)
    {
        if (data.stream().allMatch(selection -> selection.tables().isEmpty())) {
            return null;
        }
        List<String> problems = configurationProblems(engine, data);
        if (!problems.isEmpty()) {
            throw new DataRowsException(problems);
        }
        RowDialect dialect = engine == Engine.MYSQL ? new MySqlRows() : new PostgresRows();

        List<Planned> planned = plan(dialect, data, scripts, connections, problems);
        if (!problems.isEmpty()) {
            throw new DataRowsException(problems);
        }
        checkEstimates(dialect, planned, problems);
        if (!problems.isEmpty()) {
            throw new DataRowsException(problems);
        }

        List<String> extensionSchemas = scripts.model().objects(Extension.class).stream().map(extension -> extension.name().schema()).sorted().toList();
        List<String> imageSchemas = scripts.selections().stream().map(selection -> selection.database().schemaName()).toList();
        StringBuilder script = new StringBuilder(ScriptHeader.of(engine, data.stream().filter(selection -> !selection.tables().isEmpty()).map(DataSelection::database).toList()))
            .append(dialect.preamble(distinct(imageSchemas, extensionSchemas, List.of("public"))));
        IdentityHashMap<Connection, Boolean> prepared = new IdentityHashMap<>();
        try {
            for (Planned table : planned) {
                try {
                    if (prepared.put(table.connection(), Boolean.TRUE) == null) {
                        List<String> connectionSchemas = scripts.selections().stream()
                            .map(ResolvedSelection::database)
                            .filter(database -> database.connection().equals(table.database().connection()))
                            .map(DatabaseSelection::schemaName)
                            .toList();
                        dialect.prepareRead(table.connection(), distinct(connectionSchemas, extensionSchemas));
                    }
                    script.append(rows(dialect, table, problems, log));
                } catch (SQLException e) {
                    throw new DataRowsException(table.ref() + ": cannot read the rows of " + table.data().name() + ": " + e.getMessage(), e);
                }
            }
        } finally {
            for (Connection connection : prepared.keySet()) {
                try {
                    dialect.endRead(connection);
                } catch (SQLException e) {
                    log.warn("Cannot reset the session after reading the data rows: " + e.getMessage());
                }
            }
        }
        if (!problems.isEmpty()) {
            throw new DataRowsException(problems);
        }
        return script.append('\n').append(dialect.postamble(planned.stream().map(Planned::table).toList(), scripts.model())).toString();
    }

    /**
     * A data table with what reading it takes.
     *
     * @param columns the columns the script inserts: every column that is not generated, in their order
     * @param primaryKey the columns of the primary key in key order
     */
    private record Planned(DatabaseSelection database, DataTable data, Table table, List<Column> columns, List<String> primaryKey, Connection connection)
    {

        String ref()
        {
            return database.ref();
        }
    }

    /** The names of the lists in their order, each once. */
    @SafeVarargs
    private static List<String> distinct(List<String>... lists)
    {
        Set<String> names = new LinkedHashSet<>();
        for (List<String> list : lists) {
            names.addAll(list);
        }
        return List.copyOf(names);
    }

    private static List<Planned> plan(RowDialect dialect, List<DataSelection> data, SchemaScripts scripts, Map<String, Connection> connections, List<String> problems)
    {
        List<Planned> planned = new ArrayList<>();
        Set<String> dataTables = new HashSet<>();
        data.forEach(selection -> selection.tables().forEach(table -> dataTables.add(selection.database().schemaName() + "." + table.name())));
        for (DataSelection selection : data) {
            DatabaseSelection database = selection.database();
            String ref = database.ref();
            ResolvedSelection resolved = scripts.selections().stream()
                .filter(candidate -> candidate.database().ref().equals(ref))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("The schema scripts do not hold " + ref));
            Connection connection = connections.get(database.connection());
            if (connection == null) {
                throw new IllegalArgumentException("No connection " + database.connection() + " was given for " + ref);
            }
            for (DataTable dataTable : selection.tables()) {
                String name = dataTable.name();
                if (resolved.views().contains(name)) {
                    problems.add(ref + ": the data table " + name + " is a view; copy the rows of the tables it reads");
                    continue;
                }
                Optional<Table> found = resolved.tables().contains(name)
                    ? scripts.model().objects(Table.class).stream().filter(table -> table.name().is(database.schemaName(), name)).findFirst()
                    : Optional.empty();
                if (found.isEmpty()) {
                    problems.add(ref + ": the data table " + name + " is not in the image; include it in the schema selection, or remove it from the data tables");
                    continue;
                }
                Table table = found.get();
                if (table.type() == Table.Type.FOREIGN) {
                    problems.add(ref + ": the data table " + name + " is a foreign table, whose rows are on another server");
                    continue;
                }
                String copiedAncestor = copiedAncestor(table, scripts, dataTables);
                if (copiedAncestor != null) {
                    problems.add(ref + ": the data table " + name + " is a partition of the data table " + copiedAncestor + ", which already copies its rows");
                    continue;
                }
                List<String> primaryKey;
                try {
                    primaryKey = dialect.primaryKey(connection, table);
                } catch (SQLException e) {
                    throw new DataRowsException(ref + ": cannot read the primary key of " + name + ": " + e.getMessage(), e);
                }
                if (primaryKey.isEmpty()) {
                    problems.add(ref + ": the data table " + name + " has no primary key, which orders its rows so that the same data always gives the same image");
                    continue;
                }
                List<Column> columns = table.columns().stream().filter(column -> column.generation() == Column.Generation.NONE).toList();
                planned.add(new Planned(database, dataTable, table, columns, primaryKey, connection));
            }
        }
        return planned;
    }

    /** The nearest table that the partition belongs to and that is a data table too, or null. */
    private static @Nullable String copiedAncestor(Table table, SchemaScripts scripts, Set<String> dataTables)
    {
        Table current = table;
        while (current.partition() && !current.parents().isEmpty()) {
            ObjectName parent = current.parents().getFirst();
            if (dataTables.contains(parent.schema() + "." + parent.name())) {
                return parent.toString();
            }
            Optional<Table> next = scripts.model().objects(Table.class).stream().filter(candidate -> candidate.name().is(parent.schema(), parent.name())).findFirst();
            if (next.isEmpty()) {
                return null;
            }
            current = next.get();
        }
        return null;
    }

    private static void checkEstimates(RowDialect dialect, List<Planned> planned, List<String> problems)
    {
        for (Planned table : planned) {
            if (table.data().migrationHistory()) {
                continue;
            }
            Long estimate;
            try {
                estimate = dialect.estimatedRows(table.connection(), table.table().name());
            } catch (SQLException e) {
                throw new DataRowsException(table.ref() + ": cannot read the row estimate of " + table.data().name() + ": " + e.getMessage(), e);
            }
            if (estimate != null && estimate > DataTable.MAX_ESTIMATED_ROWS) {
                problems.add(table.ref() + ": the data table " + table.data().name() + " has about " + estimate + " rows, more than " + DataTable.MAX_ESTIMATED_ROWS
                    + ". The estimate covers the whole table, so where and maxRows do not lower it. Pick a table under the limit, or insert these rows in the test setup");
            }
        }
    }

    /** The insert statements of one table, or a comment when it has no rows. */
    private static String rows(RowDialect dialect, Planned table, List<String> problems, BuildLog log) throws SQLException
    {
        String query = query(dialect, table);
        List<String> rows = new ArrayList<>();
        long cap = table.data().effectiveMaxRows();
        try (Statement statement = table.connection().createStatement(); ResultSet rs = statement.executeQuery(query)) {
            while (rs.next()) {
                if (rows.size() >= cap) {
                    problems.add(table.ref() + ": the data table " + table.data().name() + " has more than " + cap
                        + " rows that match. Raise maxRows or narrow the where; nothing is truncated");
                    return "";
                }
                List<String> values = new ArrayList<>(table.columns().size());
                for (int i = 0; i < table.columns().size(); i++) {
                    values.add(dialect.literal(rs, i + 1, table.columns().get(i)));
                }
                rows.add("(" + String.join(", ", values) + ")");
            }
        }
        log.info(table.ref() + ": " + rows.size() + " rows of " + table.data().name());
        String target = dialect.qualified(table.table().name());
        if (rows.isEmpty()) {
            if (table.data().migrationHistory()) {
                problems.add(table.ref() + ": the history table " + table.data().name() + " is empty, so the tests would run every migration from scratch");
            }
            return "-- " + ScriptHeader.oneLine(table.table().name().toString()) + ": no rows\n";
        }
        String insert = "INSERT INTO " + target + " (" + table.columns().stream().map(column -> dialect.quote(column.name().name())).collect(Collectors.joining(", ")) + ")"
            + dialect.insertOptions(table.table()) + " VALUES\n";
        StringBuilder sql = new StringBuilder(insert);
        int statementStart = 0;
        for (int i = 0; i < rows.size(); i++) {
            String row = rows.get(i);
            sql.append(row);
            boolean last = i == rows.size() - 1;
            if (last) {
                sql.append(";\n");
            } else if (sql.length() - statementStart >= STATEMENT_CHARACTERS) {
                sql.append(";\n");
                statementStart = sql.length();
                sql.append(insert);
            } else {
                sql.append(",\n");
            }
        }
        return sql.toString();
    }

    /** The select of a table's rows: the condition in parentheses on lines of its own, so a trailing comment could not swallow the rest. */
    private static String query(RowDialect dialect, Planned table)
    {
        StringBuilder query = new StringBuilder("SELECT ")
            .append(table.columns().stream().map(dialect::selectExpression).collect(Collectors.joining(", ")))
            .append("\nFROM ").append(dialect.from(table.table()));
        String where = table.data().where();
        if (where != null) {
            query.append("\nWHERE (\n").append(where).append("\n)");
        }
        query.append("\nORDER BY ").append(table.primaryKey().stream().map(dialect::quote).collect(Collectors.joining(", ")));
        if (!table.data().migrationHistory()) {
            query.append("\nLIMIT ").append(table.data().effectiveMaxRows() + 1);
        }
        return query.toString();
    }
}
