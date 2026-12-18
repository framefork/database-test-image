package org.framefork.database.test.image.internal.data;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import org.framefork.schema.dump.Column;
import org.framefork.schema.dump.Identifier;
import org.framefork.schema.dump.ObjectName;
import org.framefork.schema.dump.SchemaModel;
import org.framefork.schema.dump.Table;
import org.jspecify.annotations.Nullable;

/**
 * Rows on MySQL.
 *
 * <p>Every value that is not binary is read as {@code CAST(… AS CHAR)}, the server's own text, so the driver converts no date, time, number or boolean. Zero
 * dates and times over 24 hours stay as they are. Binary values, bits and geometries are read as bytes and written as hexadecimal literals. A {@code FLOAT}
 * is read as {@code CAST(… AS DOUBLE)}: its own text has only six digits, so 16777216 would load as 16777200, while the double's text rounds back to the
 * same float.
 *
 * <p>Strings escape CR, LF and NUL: the {@code mysql} client that loads the script turns a raw CR LF into LF, and a raw NUL ends the statement. The script
 * relies on backslash escapes, so its {@code sql_mode} has no {@code NO_BACKSLASH_ESCAPES}.
 */
final class MySqlRows implements RowDialect
{

    /** Types read as bytes, by the first word of the type. */
    private static final Set<String> BINARY_TYPES = Set.of("binary", "varbinary", "tinyblob", "blob", "mediumblob", "longblob", "bit", "geometry", "point", "linestring",
        "polygon", "multipoint", "multilinestring", "multipolygon", "geometrycollection", "geomcollection", "vector");

    /** Types written without quotes when the server's text is a plain number, by the first word of the type. */
    private static final Set<String> NUMERIC_TYPES = Set.of("tinyint", "smallint", "mediumint", "int", "integer", "bigint", "decimal", "numeric", "float", "double",
        "real");

    private static final Pattern NUMBER = Pattern.compile("-?\\d+(\\.\\d+)?([eE][-+]?\\d+)?");

    /**
     * {@code NO_AUTO_VALUE_ON_ZERO} keeps a stored id 0. Strict, so a value that does not fit fails the build, but without {@code NO_ZERO_DATE} and
     * {@code NO_ZERO_IN_DATE}, and with {@code ALLOW_INVALID_DATES}, so every date that production holds loads.
     */
    static final String SQL_MODE = "NO_AUTO_VALUE_ON_ZERO,STRICT_ALL_TABLES,ALLOW_INVALID_DATES,NO_ENGINE_SUBSTITUTION";

    @Override
    public String quote(String identifier)
    {
        return "`" + identifier.replace("`", "``") + "`";
    }

    @Override
    public @Nullable Long estimatedRows(Connection connection, ObjectName table) throws SQLException
    {
        try (PreparedStatement statement = connection.prepareStatement("SELECT TABLE_ROWS FROM information_schema.TABLES WHERE TABLE_SCHEMA = ? AND TABLE_NAME = ?")) {
            statement.setString(1, table.schema());
            statement.setString(2, table.name());
            try (ResultSet rs = statement.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                long rows = rs.getLong(1);
                return rs.wasNull() ? null : rows;
            }
        }
    }

    /** From the model, which holds the columns of a MySQL key, the generated invisible primary key {@code my_row_id} included. */
    @Override
    public List<String> primaryKey(Connection connection, Table table)
    {
        return table.constraints().stream()
            .filter(constraint -> constraint.type() == Table.ConstraintType.PRIMARY_KEY)
            .findFirst()
            .map(constraint -> constraint.columns().stream().map(Identifier::name).toList())
            .orElse(List.of());
    }

    /** A MySQL condition names other databases' tables with their database, so the session needs nothing. */
    @Override
    public void prepareRead(Connection connection, List<String> searchPath)
    {
    }

    @Override
    public void endRead(Connection connection)
    {
    }

    @Override
    public String from(Table table)
    {
        return qualified(table.name());
    }

    @Override
    public String selectExpression(Column column)
    {
        String name = quote(column.name().name());
        String type = typeWord(column);
        if (BINARY_TYPES.contains(type)) {
            return name;
        }
        return "float".equals(type) ? "CAST(" + name + " AS DOUBLE)" : "CAST(" + name + " AS CHAR)";
    }

    @Override
    public String literal(ResultSet rs, int index, Column column) throws SQLException
    {
        if (BINARY_TYPES.contains(typeWord(column))) {
            byte[] bytes = rs.getBytes(index);
            return bytes == null ? "NULL" : "X'" + HexFormat.of().withUpperCase().formatHex(bytes) + "'";
        }
        String text = rs.getString(index);
        if (text == null) {
            return "NULL";
        }
        if (NUMERIC_TYPES.contains(typeWord(column)) && NUMBER.matcher(text).matches()) {
            return text;
        }
        return string(text);
    }

    @Override
    public String insertOptions(Table table)
    {
        return "";
    }

    @Override
    public String preamble(List<String> searchPath)
    {
        return "SET NAMES utf8mb4;\nSET time_zone = '+00:00';\nSET SESSION sql_mode = '" + SQL_MODE + "';\nSET FOREIGN_KEY_CHECKS = 0;\n\n";
    }

    /** An {@code AUTO_INCREMENT} counter follows the inserted ids by itself, and an empty table keeps the counter it was created with. */
    @Override
    public String postamble(List<Table> tables, SchemaModel model)
    {
        return "SET FOREIGN_KEY_CHECKS = 1;\n";
    }

    static String string(String text)
    {
        StringBuilder literal = new StringBuilder(text.length() + 2).append('\'');
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            switch (c) {
                case '\'' -> literal.append("''");
                case '\\' -> literal.append("\\\\");
                case '\r' -> literal.append("\\r");
                case '\n' -> literal.append("\\n");
                case '\0' -> literal.append("\\0");
                default -> literal.append(c);
            }
        }
        return literal.append('\'').toString();
    }

    /** The type without its arguments and attributes, such as {@code bigint} for {@code bigint unsigned} or {@code enum} for {@code enum('a','b')}. */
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
