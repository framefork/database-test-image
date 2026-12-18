package org.framefork.database.test.image.internal.data;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import org.framefork.schema.dump.Column;
import org.framefork.schema.dump.ObjectName;
import org.framefork.schema.dump.SchemaModel;
import org.framefork.schema.dump.Table;
import org.jspecify.annotations.Nullable;

/** What reading and writing rows takes on one engine. */
interface RowDialect
{

    String quote(String identifier);

    default String qualified(ObjectName name)
    {
        return quote(name.schema()) + "." + quote(name.name());
    }

    /** The catalog's estimate of the table's rows, or null when the catalog does not know. */
    @Nullable Long estimatedRows(Connection connection, ObjectName table) throws SQLException;

    /** The columns of the table's primary key in key order; empty when it has none. */
    List<String> primaryKey(Connection connection, Table table) throws SQLException;

    /**
     * Prepares the session to read rows, once per connection.
     *
     * @param searchPath the schemas that names in a {@code where} resolve against, in their order
     */
    void prepareRead(Connection connection, List<String> searchPath) throws SQLException;

    /** Puts back what {@link #prepareRead} changed, so later reads on the connection see the pinned session. */
    void endRead(Connection connection) throws SQLException;

    /** The table as the {@code FROM} of the query names it. */
    String from(Table table);

    /** The column in the select list, such that {@link #literal} can read it. */
    String selectExpression(Column column);

    /** The value of the result's column as an SQL literal that gives the same value in the image, or {@code NULL}. */
    String literal(ResultSet rs, int index, Column column) throws SQLException;

    /** What comes between {@code INSERT INTO t (…)} and {@code VALUES}, such as {@code OVERRIDING SYSTEM VALUE}. */
    String insertOptions(Table table);

    /**
     * The statements before the first insert.
     *
     * @param searchPath the schemas that functions called by checks, defaults and generated columns resolve unqualified names against, in their order
     */
    String preamble(List<String> searchPath);

    /** The statements after the last insert, for the tables of the data script and every object of the image. */
    String postamble(List<Table> tables, SchemaModel model);
}
