package org.framefork.database.test.image.gradle;

import java.time.Duration;
import org.gradle.api.Action;
import org.gradle.api.GradleException;
import org.gradle.api.Named;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Nested;

/**
 * One production database server, made by {@code mysql("name") { }} or {@code postgres("name") { }}: exactly one of {@link #jdbc} and {@link #cloudSql}. The
 * second of the two blocks fails in the build script line that calls it.
 */
public abstract class ConnectionSpec implements Named
{

    private boolean jdbcConfigured;
    private boolean cloudSqlConfigured;

    public ConnectionSpec()
    {
        getStatementTimeout().convention(Duration.ofSeconds(15));
        getLockTimeout().convention(Duration.ofSeconds(10));
        getConnectTimeout().convention(Duration.ofSeconds(30));
    }

    @Override
    public abstract String getName();

    /** {@code mysql} or {@code postgres}, set by the function that made the connection. */
    public abstract Property<String> getEngine();

    /** How long one statement may run; 15 seconds by default. */
    public abstract Property<Duration> getStatementTimeout();

    /** How long a statement may wait for a lock; 10 seconds by default. */
    public abstract Property<Duration> getLockTimeout();

    /** How long opening the connection may take; 30 seconds by default. */
    public abstract Property<Duration> getConnectTimeout();

    @Nested
    public abstract JdbcSpec getJdbc();

    /** A connection through a JDBC URL. */
    public void jdbc(Action<? super JdbcSpec> action)
    {
        if (cloudSqlConfigured) {
            throw bothKinds();
        }
        jdbcConfigured = true;
        action.execute(getJdbc());
    }

    @Nested
    public abstract CloudSqlSpec getCloudSql();

    /** A connection through the Cloud SQL Java connector, which the plugin then puts on the worker class path. */
    public void cloudSql(Action<? super CloudSqlSpec> action)
    {
        if (jdbcConfigured) {
            throw bothKinds();
        }
        cloudSqlConfigured = true;
        action.execute(getCloudSql());
    }

    boolean jdbcConfigured()
    {
        return jdbcConfigured;
    }

    boolean cloudSqlConfigured()
    {
        return cloudSqlConfigured;
    }

    private GradleException bothKinds()
    {
        return new GradleException("databaseTestImages { connections { " + getName() + " } } configures both jdbc { } and cloudSql { }; keep one of them.");
    }
}
