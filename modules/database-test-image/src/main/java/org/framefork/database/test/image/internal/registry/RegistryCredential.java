package org.framefork.database.test.image.internal.registry;

import org.framefork.database.test.image.internal.connection.Secret;

/**
 * A credential for a registry from Docker's configuration.
 *
 * @param username the user name; Docker writes {@code <token>} for an identity token
 * @param secret the password, or the identity token
 */
public record RegistryCredential(String username, Secret secret)
{

    /** The user name by which Docker marks an identity token, which a token server takes as a refresh token instead of a password. */
    static final String IDENTITY_TOKEN_USER = "<token>";

    public boolean identityToken()
    {
        return username.equals(IDENTITY_TOKEN_USER);
    }
}
