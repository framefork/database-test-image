package org.framefork.database.test.image.manifest;

import java.io.Serial;
import java.io.Serializable;
import org.jspecify.annotations.Nullable;

/**
 * The accounts that the image bakes in, from its {@code credentials} block. They are the test image's own, never those of a production connection.
 * {@link #toString()} leaves the passwords out.
 *
 * @param user the account tests connect as
 * @param password the password of {@code user}
 * @param database the database that {@code user} connects to; on PostgreSQL the schemas of {@link Database#schemaName()} are in it
 * @param rootPassword MySQL's root password, when the configuration sets one; otherwise {@code null}, and root has {@code password}
 */
public record Credentials(String user, String password, String database, @Nullable String rootPassword) implements Serializable
{

    @Serial
    private static final long serialVersionUID = 1L;

    /** @throws ManifestException when a component other than {@code rootPassword} is missing */
    public Credentials
    {
        Required.value(user, "credentials.user");
        Required.value(password, "credentials.password");
        Required.value(database, "credentials.database");
    }

    /** MySQL's root password: {@code rootPassword} when the manifest has one, {@code password} otherwise. */
    public String effectiveRootPassword()
    {
        return rootPassword != null ? rootPassword : password;
    }

    @Override
    public String toString()
    {
        return "Credentials[user=" + user + ", password=(hidden), database=" + database + ", rootPassword=" + (rootPassword != null ? "(hidden)" : "(none)") + "]";
    }
}
