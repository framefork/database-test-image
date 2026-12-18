package org.framefork.database.test.image.internal.archive;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import org.framefork.database.test.image.internal.connection.Engine;
import org.jspecify.annotations.Nullable;

/**
 * Reads the rows of a Flyway history table that the archive planner needs, in the order Flyway wrote them.
 *
 * <p>The query names the table with its schema and reads only Flyway's own columns, so it works in a session whose {@code search_path} is empty.
 */
public final class HistoryReader
{

    private HistoryReader()
    {
    }

    /**
     * @param ref how messages name the history, such as {@code shopProduction.shop.flyway_schema_history}
     * @throws ArchiveException when the table cannot be read, for example because it does not exist
     */
    public static List<HistoryRow> read(Connection connection, Engine engine, String schema, String table, String ref)
    {
        String qualified = qualified(engine, schema, table);
        List<HistoryRow> rows = new ArrayList<>();
        try (Statement statement = connection.createStatement();
            ResultSet rs = statement.executeQuery("SELECT installed_rank, version, type, checksum, success FROM " + qualified + " ORDER BY installed_rank")) {
            while (rs.next()) {
                int checksumValue = rs.getInt(4);
                Integer checksum = rs.wasNull() ? null : checksumValue;
                rows.add(new HistoryRow(rs.getInt(1), rs.getString(2), String.valueOf(rs.getString(3)), checksum, rs.getBoolean(5)));
            }
        } catch (SQLException e) {
            throw new ArchiveException(List.of("Cannot read the migration history " + ref + ": " + e.getMessage()));
        }
        return rows;
    }

    /** How far a history is: its row count and its highest {@code installed_rank}, null for an empty table. */
    public record Mark(long rows, @Nullable Integer highestRank)
    {
    }

    /** Returns how far the history is, or null when it cannot be read, which the later reads of the table report. */
    public static @Nullable Mark mark(Connection connection, Engine engine, String schema, String table)
    {
        try (Statement statement = connection.createStatement();
            ResultSet rs = statement.executeQuery("SELECT COUNT(*), MAX(installed_rank) FROM " + qualified(engine, schema, table))) {
            if (!rs.next()) {
                return null;
            }
            long count = rs.getLong(1);
            int highest = rs.getInt(2);
            return new Mark(count, rs.wasNull() ? null : highest);
        } catch (SQLException e) {
            return null;
        }
    }

    private static String qualified(Engine engine, String schema, String table)
    {
        String quote = engine == Engine.MYSQL ? "`" : "\"";
        return quote + schema.replace(quote, quote + quote) + quote + "." + quote + table.replace(quote, quote + quote) + quote;
    }
}
