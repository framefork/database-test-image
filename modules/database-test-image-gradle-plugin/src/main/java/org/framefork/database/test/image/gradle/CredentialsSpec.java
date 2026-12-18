package org.framefork.database.test.image.gradle;

import org.gradle.api.provider.Property;

/** {@code credentials { }} of an image: the account the tests sign in with. It is baked into the image, so it is no secret. */
public abstract class CredentialsSpec
{

    public abstract Property<String> getUser();

    public abstract Property<String> getPassword();

    /** The database the image creates for the user. */
    public abstract Property<String> getDatabase();

    /** MySQL only; the password by default. */
    public abstract Property<String> getRootPassword();
}
