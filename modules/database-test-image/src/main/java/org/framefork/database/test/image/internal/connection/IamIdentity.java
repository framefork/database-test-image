package org.framefork.database.test.image.internal.connection;

import java.nio.file.Path;
import org.jspecify.annotations.Nullable;

/**
 * Finds the Google account that the Cloud SQL connector signs in with, when a connection with IAM authentication names no database user. The default is
 * {@link GoogleCredentialsIdentity}; tests replace it, because finding the e-mail of a person's credentials needs a call to Google.
 */
public interface IamIdentity
{

    /**
     * @param credentialsFile the credentials file of the connection, or null for the application default credentials
     * @return the identity's e-mail address
     * @throws ConnectionException when no identity can be found, with what was tried, but without the connection's name
     */
    Identity find(@Nullable Path credentialsFile);

    /**
     * @param email the e-mail address of the account
     * @param source where it came from, for the log, such as the credentials file
     */
    record Identity(String email, String source)
    {
    }
}
