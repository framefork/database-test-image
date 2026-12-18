package org.framefork.database.test.image.internal.image;

import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * The accounts the official image's entrypoint creates before the init scripts run. They are baked into the image and are no secret: the tests connect
 * with them, and a data-dir image ignores the credentials that a container is started with.
 *
 * @param user the user the tests connect as; not {@code root} on MySQL, whose entrypoint refuses it
 * @param password the user's password
 * @param database the database the entrypoint creates for the user
 * @param rootPassword MySQL's root password, or null for {@link #password()}; ignored on PostgreSQL, where the user is the superuser
 */
public record ImageCredentials(String user, String password, String database, @Nullable String rootPassword)
{

    public ImageCredentials
    {
        List<String> values = new ArrayList<>(List.of(user, password, database));
        if (rootPassword != null) {
            values.add(rootPassword);
        }
        if (values.stream().anyMatch(value -> value.isEmpty() || value.chars().anyMatch(Character::isISOControl))) {
            throw new IllegalArgumentException("Credentials must not be empty or hold line breaks or other control characters");
        }
    }

    public String effectiveRootPassword()
    {
        return rootPassword != null ? rootPassword : password;
    }
}
