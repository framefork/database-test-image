package org.framefork.database.test.image.gradle;

import org.gradle.api.provider.Property;

/**
 * {@code jdbc { }} of a connection.
 *
 * <p>Set the password from a provider, such as {@code providers.environmentVariable("SHOP_DB_PASSWORD")}: Gradle reads it when the task runs, and it is in
 * no configuration cache entry. A literal password is stored in the entry, which Gradle encrypts.
 */
public abstract class JdbcSpec
{

    /** A {@code jdbc:mysql:} or {@code jdbc:postgresql:} URL without credentials; a PostgreSQL URL names the database. */
    public abstract Property<String> getUrl();

    public abstract Property<String> getUsername();

    public abstract Property<String> getPassword();
}
