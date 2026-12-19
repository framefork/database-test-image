package org.framefork.database.test.image.internal.connection;

import java.util.Locale;
import java.util.function.Consumer;

/** Gives a Cloud SQL connection with IAM authentication and no user name the user name of the Google account it signs in with. */
public final class IamUsers
{

    private IamUsers()
    {
    }

    /**
     * Returns the connection with its user name. A connection that has one, or signs in with a password, is returned as it is. With impersonation the account
     * is the impersonated service account; otherwise {@code identity} finds it. The user name has the form that Cloud SQL gives the account: on MySQL the part
     * of the e-mail before {@code @}, on PostgreSQL the e-mail, a service account's without {@code .gserviceaccount.com}.
     *
     * @param log receives one line that names the derived user name
     * @throws ConnectionException when the account cannot be found, with what was tried
     */
    public static ConnectionSpec.CloudSql withUser(ConnectionSpec.CloudSql spec, IamIdentity identity, Consumer<String> log)
    {
        if (spec.username() != null || !spec.iamAuthentication()) {
            return spec;
        }
        String email;
        String source;
        String impersonated = spec.impersonateServiceAccount();
        if (impersonated != null) {
            email = impersonated;
            source = "the impersonated service account";
        } else {
            IamIdentity.Identity found;
            try {
                found = identity.find(spec.credentialsFile());
            } catch (ConnectionException e) {
                throw new ConnectionException("Connection " + spec.name() + ": the connection names no user, and the Google account of its IAM authentication cannot"
                    + " be found: " + e.getMessage() + ". Set the connection's username to skip this lookup", e);
            }
            email = found.email();
            source = found.source();
        }
        String user = CloudSqlTarget.iamUserName(spec.engine(), email.toLowerCase(Locale.ROOT));
        log.accept("Connection " + spec.name() + ": signs in as the IAM user " + user + ", derived from " + source);
        return new ConnectionSpec.CloudSql(spec.name(), spec.engine(), spec.instance(), user, spec.ipType(), spec.credentialsFile(), spec.impersonateServiceAccount(),
            spec.password(), spec.database(), spec.timeouts());
    }
}
