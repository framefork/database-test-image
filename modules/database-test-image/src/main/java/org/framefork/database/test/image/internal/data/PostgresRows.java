package org.framefork.database.test.image.internal.data;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.framefork.schema.dump.Column;
import org.framefork.schema.dump.ObjectKind;
import org.framefork.schema.dump.ObjectName;
import org.framefork.schema.dump.Reference;
import org.framefork.schema.dump.SchemaModel;
import org.framefork.schema.dump.Table;
import org.framefork.schema.dump.View;
import org.jspecify.annotations.Nullable;

/**
 * Rows on PostgreSQL.
 *
 * <p>Every value is read cast to text and written as an untyped literal, which takes the column's type on insert: arrays, JSON, ranges, composite values and
 * {@code bytea} in its hexadecimal form included. The reading session pins the output formats, and the script sets the same input formats.
 *
 * <p>The script inserts with {@code session_replication_role = replica}, which skips foreign key checks. Its {@code search_path} holds the image's schemas,
 * the schemas of its extensions and {@code public}: the schema script qualifies every name, but the body of a function that a check or a generated column
 * calls may not. After the rows, every sequence that a data table's column takes its values from moves to the column's highest value, or lowest for a
 * descending sequence, so the next generated id does not collide. The sequence of an empty table keeps the start value that the schema gave it. Then every
 * materialized view is refreshed, as the schema created it over empty tables, also one that production keeps {@code WITH NO DATA}, which the model does not
 * show.
 */
final class PostgresRows implements RowDialect
{

    /** A column default that takes the next value of a sequence, such as {@code nextval('app.orders_id_seq'::regclass)}, alone or inside an expression. */
    private static final Pattern NEXTVAL = Pattern.compile("nextval\\('((?:[^']|'')+)'::regclass\\)");

    /** Types whose values a sequence can be moved to, by the first word of the type. */
    private static final Set<String> NUMBER_TYPES = Set.of("smallint", "integer", "bigint", "numeric", "decimal", "int", "int2", "int4", "int8");

    @Override
    public String quote(String identifier)
    {
        return "\"" + identifier.replace("\"", "\"\"") + "\"";
    }

    /**
     * {@code reltuples}, where a negative value means that nobody analyzed the table. A partitioned table has no estimate of its own, so its leaf
     * partitions are summed.
     */
    @Override
    public @Nullable Long estimatedRows(Connection connection, ObjectName table) throws SQLException
    {
        try (PreparedStatement statement = connection.prepareStatement("""
            SELECT c.relkind, c.reltuples,
                (SELECT pg_catalog.sum(p.reltuples) FROM pg_catalog.pg_partition_tree(c.oid) t JOIN pg_catalog.pg_class p ON p.oid = t.relid
                    WHERE t.isleaf AND p.reltuples >= 0)
            FROM pg_catalog.pg_class c
            JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace
            WHERE n.nspname = ? AND c.relname = ?
            """)) {
            statement.setString(1, table.schema());
            statement.setString(2, table.name());
            try (ResultSet rs = statement.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                double estimate = "p".equals(rs.getString(1)) ? rs.getDouble(3) : rs.getDouble(2);
                return rs.wasNull() || estimate < 0 ? null : (long) estimate;
            }
        }
    }

    /** From {@code pg_index}, up to {@code indnkeyatts}, which leaves out the {@code INCLUDE} columns. The model holds only the constraint's text. */
    @Override
    public List<String> primaryKey(Connection connection, Table table) throws SQLException
    {
        List<String> columns = new ArrayList<>();
        try (PreparedStatement statement = connection.prepareStatement("""
            SELECT a.attname
            FROM pg_catalog.pg_index i
            JOIN pg_catalog.pg_class c ON c.oid = i.indrelid
            JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace
            CROSS JOIN pg_catalog.generate_series(0, i.indnkeyatts - 1) AS k(position)
            JOIN pg_catalog.pg_attribute a ON a.attrelid = c.oid AND a.attnum = i.indkey[k.position]
            WHERE n.nspname = ? AND c.relname = ? AND i.indisprimary
            ORDER BY k.position
            """)) {
            statement.setString(1, table.name().schema());
            statement.setString(2, table.name().name());
            try (ResultSet rs = statement.executeQuery()) {
                while (rs.next()) {
                    columns.add(Objects.requireNonNull(rs.getString(1), "attname"));
                }
            }
        }
        return columns;
    }

    /**
     * Row-level security could hide rows from the reading user without an error; turned off, the read fails instead. The {@code search_path} lets a
     * {@code where} use the types and operators of an extension, such as {@code citext}, as production does.
     */
    @Override
    public void prepareRead(Connection connection, List<String> searchPath) throws SQLException
    {
        try (PreparedStatement statement = connection.prepareStatement(
            "SELECT pg_catalog.set_config('row_security', 'off', false), pg_catalog.set_config('search_path', ?, false)")) {
            statement.setString(1, searchPath(searchPath));
            statement.executeQuery().close();
        }
    }

    @Override
    public void endRead(Connection connection) throws SQLException
    {
        try (Statement statement = connection.createStatement()) {
            statement.executeQuery("SELECT pg_catalog.set_config('search_path', '', false)").close();
        }
    }

    /** A partitioned table holds the rows of its partitions; any other table is read without the rows of the tables that inherit from it. */
    @Override
    public String from(Table table)
    {
        return (table.type() == Table.Type.PARTITIONED ? "" : "ONLY ") + qualified(table.name());
    }

    @Override
    public String selectExpression(Column column)
    {
        return quote(column.name().name()) + "::text";
    }

    @Override
    public String literal(ResultSet rs, int index, Column column) throws SQLException
    {
        String text = rs.getString(index);
        return text == null ? "NULL" : string(text);
    }

    @Override
    public String insertOptions(Table table)
    {
        boolean always = table.columns().stream().anyMatch(column -> column.identity() == Column.Identity.ALWAYS && column.generation() == Column.Generation.NONE);
        return always ? " OVERRIDING SYSTEM VALUE" : "";
    }

    @Override
    public String preamble(List<String> searchPath)
    {
        return """
            SET session_replication_role = replica;
            SET standard_conforming_strings = on;
            SET DateStyle = 'ISO, MDY';
            SET IntervalStyle = 'postgres';
            SET TimeZone = 'UTC';
            SET search_path = %s;

            """.formatted(searchPath(searchPath));
    }

    private String searchPath(List<String> schemas)
    {
        return String.join(", ", schemas.stream().map(this::quote).toList());
    }

    @Override
    public String postamble(List<Table> tables, SchemaModel model)
    {
        StringBuilder sql = new StringBuilder("SET session_replication_role = DEFAULT;\n");
        Map<String, List<String>> columnsBySequence = new LinkedHashMap<>();
        for (Table table : tables) {
            for (Column column : table.columns()) {
                String sequence = sequenceOf(column);
                if (sequence != null) {
                    columnsBySequence.computeIfAbsent(sequence, key -> new ArrayList<>())
                        .add("SELECT " + quote(column.name().name()) + " AS v FROM " + qualified(table.name()));
                }
            }
        }
        if (!columnsBySequence.isEmpty()) {
            sql.append('\n');
        }
        columnsBySequence.forEach((sequence, selects) -> sql
            .append("SELECT pg_catalog.setval(s.seqrelid, (CASE WHEN s.seqincrement > 0 THEN v.high ELSE v.low END)::bigint)\n")
            .append("FROM pg_catalog.pg_sequence s, (SELECT pg_catalog.max(v) AS high, pg_catalog.min(v) AS low FROM (").append(String.join(" UNION ALL ", selects))
            .append(") u) v\n")
            .append("WHERE s.seqrelid = ").append(string(sequence)).append("::regclass AND v.high IS NOT NULL\n")
            .append("    AND CASE WHEN s.seqincrement > 0 THEN v.high ELSE v.low END BETWEEN s.seqmin AND s.seqmax;\n"));

        List<View> refreshed = materializedViewsInOrder(model);
        if (!refreshed.isEmpty()) {
            sql.append('\n');
        }
        refreshed.forEach(view -> sql.append("REFRESH MATERIALIZED VIEW ").append(qualified(view.name())).append(";\n"));
        return sql.toString();
    }

    /**
     * The sequence that the column takes its values from, as text for {@code regclass}: the sequence of an identity column, or of a {@code nextval} default.
     * A default that uses {@code nextval} inside an expression counts only for a number column, whose highest value can move the sequence.
     */
    private static @Nullable String sequenceOf(Column column)
    {
        if (column.generation() != Column.Generation.NONE) {
            return null;
        }
        Column.IdentitySequence identity = column.identitySequence();
        if (column.identity() != Column.Identity.NONE && identity != null) {
            return identity.name().sql();
        }
        String defaultValue = column.defaultValue();
        if (defaultValue == null) {
            return null;
        }
        Matcher matcher = NEXTVAL.matcher(defaultValue);
        if (matcher.matches() || (matcher.reset().find() && NUMBER_TYPES.contains(typeWord(column)))) {
            return matcher.group(1).replace("''", "'");
        }
        return null;
    }

    /** The materialized views, each after the views and materialized views it reads, and otherwise by name. */
    private static List<View> materializedViewsInOrder(SchemaModel model)
    {
        Map<String, View> views = new HashMap<>();
        model.objects(View.class).forEach(view -> views.put(view.name().toString(), view));
        List<View> ordered = new ArrayList<>();
        Set<String> visited = new HashSet<>();
        views.keySet().stream().sorted().forEach(name -> visit(name, views, visited, ordered));
        return ordered.stream().filter(View::materialized).toList();
    }

    private static void visit(String name, Map<String, View> views, Set<String> visited, List<View> ordered)
    {
        View view = views.get(name);
        if (view == null || !visited.add(name)) {
            return;
        }
        view.dependsOn().stream()
            .filter(reference -> reference.kind() == ObjectKind.VIEW || reference.kind() == ObjectKind.MATERIALIZED_VIEW)
            .map(Reference::name)
            .map(ObjectName::toString)
            .sorted()
            .forEach(target -> visit(target, views, visited, ordered));
        ordered.add(view);
    }

    static String string(String text)
    {
        return "'" + text.replace("'", "''") + "'";
    }

    /** The type without its arguments, such as {@code numeric} for {@code numeric(10,0)}. */
    private static String typeWord(Column column)
    {
        String sql = column.type().sql().toLowerCase(Locale.ROOT).trim();
        int end = 0;
        while (end < sql.length() && (Character.isLetterOrDigit(sql.charAt(end)) || sql.charAt(end) == '_')) {
            end++;
        }
        return sql.substring(0, end);
    }
}
