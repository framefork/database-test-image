package org.framefork.database.test.image.internal.connection;

import java.nio.file.Path;
import java.util.Locale;
import org.jspecify.annotations.Nullable;

/**
 * A production database to read from, by name. The password, if any, is a {@link Secret}, and a JDBC URL prints without its query and its credentials, so
 * {@code toString()} never shows a password.
 */
public sealed interface ConnectionSpec
{

    /** The name the configuration gives the connection, which messages use. */
    String name();

    Engine engine();

    Timeouts timeouts();

    /** A plain JDBC URL, which may carry neither credentials nor the parameters that {@link Connections} pins. */
    record Jdbc(String name, Engine engine, String url, String username, @Nullable Secret password, Timeouts timeouts) implements ConnectionSpec
    {

        @Override
        public String toString()
        {
            return "Jdbc[name=" + name + ", engine=" + engine + ", url=" + JdbcUrl.redacted(url) + ", username=" + username + ", password=" + password
                + ", timeouts=" + timeouts + "]";
        }
    }

    /**
     * A Cloud SQL instance, through Google's Cloud SQL Java connector. Without a password the connection uses IAM database authentication, with a password the
     * built-in one.
     *
     * @param instance {@code project:region:instance}
     * @param username the database user; null with IAM authentication takes it from the Google account, see {@link IamUsers}
     * @param ipType which address of the instance to use; null tries the public one, then the private one, as the connector does
     * @param credentialsFile a service account key; null uses Application Default Credentials
     * @param impersonateServiceAccount a service account to act as, which then is the database user; only with IAM authentication
     * @param database the database to connect to; required on PostgreSQL, where a connection is to one database
     */
    record CloudSql(
        String name,
        Engine engine,
        String instance,
        @Nullable String username,
        @Nullable IpType ipType,
        @Nullable Path credentialsFile,
        @Nullable String impersonateServiceAccount,
        @Nullable Secret password,
        @Nullable String database,
        Timeouts timeouts
    ) implements ConnectionSpec
    {

        public boolean iamAuthentication()
        {
            return password == null;
        }
    }

    /** The address of a Cloud SQL instance to connect to. */
    enum IpType
    {

        PUBLIC,

        PRIVATE,

        PSC,
        ;

        /** Reads {@code public}, {@code private} or {@code psc}, in any case. */
        public static IpType parse(String text)
        {
            for (IpType type : values()) {
                if (type.name().equals(text.toUpperCase(Locale.ROOT))) {
                    return type;
                }
            }
            throw new IllegalArgumentException("The IP type '" + text + "' is none of public, private, psc");
        }
    }
}
