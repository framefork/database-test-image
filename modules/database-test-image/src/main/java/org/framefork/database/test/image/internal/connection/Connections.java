package org.framefork.database.test.image.internal.connection;

import java.lang.reflect.InvocationTargetException;
import java.sql.Connection;
import java.sql.Driver;
import java.sql.SQLException;
import java.util.List;
import java.util.Properties;

/**
 * Opens pinned, read-only sessions to production databases.
 *
 * <p>The JDBC driver is loaded by its class name from a given class loader and called directly. {@link java.sql.DriverManager} would refuse a driver of a
 * class loader other than the caller's, which is what a Gradle worker has. The drivers are never part of this library: the caller puts them on the class
 * path, and the Cloud SQL connector too when a connection uses it. The connector loads its socket factory through the thread's context class loader, so
 * the caller sets that to the same loader.
 */
public final class Connections
{

    private Connections()
    {
    }

    /**
     * Opens a connection and pins its session with {@link PinnedSession}.
     *
     * @throws ConnectionException when the driver is missing, the settings are invalid, or the database refuses; the message names the connection and
     *     never holds the password
     */
    public static Connection open(ConnectionSpec spec, ClassLoader classLoader)
    {
        JdbcTarget target = target(spec);
        Properties properties = target.properties();
        properties.putAll(driverProperties(spec.engine(), spec.timeouts()));

        Driver driver = driver(spec, classLoader);
        Connection connection;
        try {
            connection = driver.connect(target.url(), properties);
        } catch (SQLException | RuntimeException e) {
            throw failure(spec, target, "cannot connect", e);
        }
        if (connection == null) {
            throw new ConnectionException("Connection " + spec.name() + ": the " + spec.engine().displayName() + " driver does not accept the URL");
        }
        try {
            PinnedSession.pin(connection, spec.engine(), spec.timeouts());
            return connection;
        } catch (SQLException | RuntimeException e) {
            try {
                connection.close();
            } catch (SQLException closing) {
                e.addSuppressed(closing);
            }
            throw failure(spec, target, "cannot make the session read only and set its timeouts", e);
        }
    }

    /**
     * One line per problem of the connection's settings, which {@link #open} would refuse, found without a driver or a network: what {@code validate}
     * checks offline. No line holds a password or any part of a URL beyond the names of refused parameters.
     */
    public static List<String> problems(ConnectionSpec spec)
    {
        return problems(spec, true);
    }

    /**
     * {@link #problems(ConnectionSpec)}, without the checks of a Cloud SQL connection that depend on its sign-in mode when {@code signInModeKnown} is false.
     */
    public static List<String> problems(ConnectionSpec spec, boolean signInModeKnown)
    {
        return switch (spec) {
            case ConnectionSpec.Jdbc jdbc -> JdbcUrl.problems(jdbc.name(), jdbc.engine(), jdbc.url());
            case ConnectionSpec.CloudSql cloudSql -> CloudSqlTarget.problems(cloudSql, signInModeKnown);
        };
    }

    private static JdbcTarget target(ConnectionSpec spec)
    {
        return switch (spec) {
            case ConnectionSpec.Jdbc jdbc -> {
                List<String> problems = JdbcUrl.problems(jdbc.name(), jdbc.engine(), jdbc.url());
                if (!problems.isEmpty()) {
                    throw new ConnectionException(String.join("\n", problems));
                }
                Properties properties = new Properties();
                properties.setProperty("user", jdbc.username());
                Secret password = jdbc.password();
                if (password != null) {
                    properties.setProperty("password", password.reveal());
                }
                yield new JdbcTarget(jdbc.url(), properties);
            }
            case ConnectionSpec.CloudSql cloudSql -> CloudSqlTarget.target(cloudSql);
        };
    }

    /**
     * A driver's message may quote the URL, as PostgreSQL's does when it cannot parse one. The message and the whole chain of causes get the redacted URL, so
     * neither a message nor a printed stack trace shows the URL's query.
     */
    private static ConnectionException failure(ConnectionSpec spec, JdbcTarget target, String what, Throwable e)
    {
        String message = e.getMessage();
        return new ConnectionException("Connection " + spec.name() + ": " + what + ": " + (message == null ? e.toString() : JdbcUrl.redact(message, target.url())),
            RedactedException.of(e, target.url()));
    }

    /** The timeouts and the time zone the driver itself needs, so neither the JVM's time zone nor a silent network can change or stall a build. */
    static Properties driverProperties(Engine engine, Timeouts timeouts)
    {
        Properties properties = new Properties();
        switch (engine) {
            case MYSQL -> {
                properties.setProperty("connectTimeout", Long.toString(timeouts.connect().toMillis()));
                properties.setProperty("socketTimeout", Long.toString(timeouts.socket().toMillis()));
                properties.setProperty("connectionTimeZone", "UTC");
                // A reconnect would open a new session without the pinned settings.
                properties.setProperty("autoReconnect", "false");
                properties.setProperty("characterEncoding", "UTF-8");
            }
            case POSTGRESQL -> {
                // PostgreSQL's driver counts these in whole seconds, at least one.
                properties.setProperty("connectTimeout", Long.toString(seconds(timeouts.connect().toMillis())));
                properties.setProperty("loginTimeout", Long.toString(seconds(timeouts.connect().toMillis())));
                properties.setProperty("socketTimeout", Long.toString(seconds(timeouts.socket().toMillis())));
                properties.setProperty("ApplicationName", "database-test-image");
            }
        }
        return properties;
    }

    private static long seconds(long millis)
    {
        return Math.max(1, (millis + 999) / 1000);
    }

    private static Driver driver(ConnectionSpec spec, ClassLoader classLoader)
    {
        Engine engine = spec.engine();
        try {
            Class<?> type = Class.forName(engine.driverClass(), true, classLoader);
            return (Driver) type.getDeclaredConstructor().newInstance();
        } catch (ClassNotFoundException e) {
            throw new ConnectionException("Connection " + spec.name() + ": the " + engine.displayName() + " JDBC driver " + engine.driverClass() + " is not on the class path; add "
                + engine.driverArtifact(), e);
        } catch (ReflectiveOperationException | ClassCastException e) {
            Throwable cause = e instanceof InvocationTargetException ? e.getCause() : null;
            cause = cause == null ? e : cause;
            throw new ConnectionException("Connection " + spec.name() + ": cannot load the " + engine.displayName() + " JDBC driver " + engine.driverClass() + ": " + cause, e);
        }
    }
}
