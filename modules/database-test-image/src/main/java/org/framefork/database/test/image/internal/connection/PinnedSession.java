package org.framefork.database.test.image.internal.connection;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;

/**
 * Pins a production session so that reading cannot change anything, cannot hold a lock for long, and gives the same text whatever the server's and the
 * JVM's defaults are.
 *
 * <ul>
 *   <li>Read only, with autocommit on, so no transaction stays open and holds locks between statements.</li>
 *   <li>A statement timeout and a lock timeout, enforced by the server, and the driver's network timeout as the backstop. The network timeout is set on the
 *       open connection, because both drivers let a URL parameter win over the properties.</li>
 *   <li>UTC, and every setting that changes how the server prints names, constants and defaults.</li>
 * </ul>
 *
 * <p>On PostgreSQL every setting goes through {@code set_config}, the empty {@code search_path} included: {@code SET search_path = ''} would set the path to
 * one schema whose name is empty.
 */
public final class PinnedSession
{

    /** MySQL 8.4's default mode. Pinned, because a server with {@code ANSI_QUOTES} prints names in a way the schema dump cannot read. */
    static final String MYSQL_SQL_MODE = "ONLY_FULL_GROUP_BY,STRICT_TRANS_TABLES,NO_ZERO_IN_DATE,NO_ZERO_DATE,ERROR_FOR_DIVISION_BY_ZERO,NO_ENGINE_SUBSTITUTION";

    private PinnedSession()
    {
    }

    /** Pins the session of a connection that was just opened. */
    public static void pin(Connection connection, Engine engine, Timeouts timeouts) throws SQLException
    {
        // MySQL's driver applies the timeout in a task it hands to the executor; running the task in this thread makes the timeout apply before the next line.
        connection.setNetworkTimeout(Runnable::run, (int) Math.min(Integer.MAX_VALUE, timeouts.socket().toMillis()));
        connection.setAutoCommit(true);
        try (Statement statement = connection.createStatement()) {
            for (String sql : statements(engine, timeouts)) {
                statement.execute(sql);
            }
        }
        connection.setReadOnly(true);
    }

    /** The statements that pin a session, in order. */
    static List<String> statements(Engine engine, Timeouts timeouts)
    {
        long statementMillis = timeouts.statement().toMillis();
        long lockMillis = timeouts.lock().toMillis();
        // MySQL counts lock waits in whole seconds, at least one.
        long lockSeconds = Math.max(1, (lockMillis + 999) / 1000);
        return switch (engine) {
            case MYSQL -> List.of(
                "SET SESSION TRANSACTION READ ONLY",
                "SET NAMES utf8mb4",
                "SET SESSION time_zone = '+00:00'",
                "SET SESSION sql_mode = '" + MYSQL_SQL_MODE + "'",
                "SET SESSION sql_quote_show_create = 1",
                "SET SESSION show_create_table_verbosity = OFF",
                "SET SESSION max_execution_time = " + statementMillis,
                "SET SESSION lock_wait_timeout = " + lockSeconds,
                "SET SESSION innodb_lock_wait_timeout = " + lockSeconds);
            case POSTGRESQL -> List.of(
                "SELECT set_config('default_transaction_read_only', 'on', false),"
                    + " set_config('statement_timeout', '" + statementMillis + "', false),"
                    + " set_config('lock_timeout', '" + lockMillis + "', false),"
                    + " set_config('idle_in_transaction_session_timeout', '" + statementMillis + "', false),"
                    + " set_config('TimeZone', 'UTC', false),"
                    + " set_config('search_path', '', false),"
                    + " set_config('quote_all_identifiers', 'off', false),"
                    + " set_config('standard_conforming_strings', 'on', false),"
                    + " set_config('DateStyle', 'ISO, MDY', false),"
                    + " set_config('IntervalStyle', 'postgres', false),"
                    + " set_config('extra_float_digits', '3', false),"
                    + " set_config('bytea_output', 'hex', false)");
        };
    }
}
