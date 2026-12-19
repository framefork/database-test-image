package org.framefork.database.test.image.gradle;

import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.Property;

/** {@code cloudSql { }} of a connection. It signs in with IAM authentication, unless a password is set. */
public abstract class CloudSqlSpec
{

    /** {@code project:region:instance}. */
    public abstract Property<String> getInstance();

    /**
     * With IAM authentication the IAM user as Cloud SQL names it, else the database user. Optional with IAM authentication: the build and archive tasks then
     * take the user name of the Google account that signs in, the impersonated service account or the account of the credentials.
     */
    public abstract Property<String> getUsername();

    /** Switches IAM authentication off. Set it from a provider, as {@link JdbcSpec#getPassword()} says. */
    public abstract Property<String> getPassword();

    /** {@code public}, {@code private} or {@code psc}; without it, the connector chooses. */
    public abstract Property<String> getIpType();

    /** A Google credentials file; without it, the application default credentials. */
    public abstract RegularFileProperty getCredentialsFile();

    /** A service account to act as; needs IAM authentication. */
    public abstract Property<String> getImpersonateServiceAccount();

    /** The database to connect to; required on PostgreSQL, where a connection belongs to one database. */
    public abstract Property<String> getDatabase();
}
