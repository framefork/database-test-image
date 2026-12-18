package org.framefork.database.test.image.internal.connection;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import java.util.regex.Pattern;

/**
 * The JDBC URL and the driver properties that make the Cloud SQL Java connector open a {@link ConnectionSpec.CloudSql} connection. Nothing here connects.
 *
 * <p>The properties follow the connector's documentation: {@code socketFactory}, {@code cloudSqlInstance}, {@code enableIamAuth}, {@code ipTypes},
 * {@code cloudSqlGoogleCredentialsPath}, {@code cloudSqlTargetPrincipal}, and the {@code lazy} refresh strategy, which suits a short task. TLS is off in the
 * driver, because the connector's socket is already encrypted. With IAM authentication the password is a fixed non-empty value, because the drivers refuse
 * an empty one.
 */
public final class CloudSqlTarget
{

    private static final Pattern INSTANCE = Pattern.compile("[^:\\s]+(:[^:\\s]+){2,3}");

    private static final String GOOGLE_ACCOUNT_DOMAIN = ".gserviceaccount.com";

    /** The password the drivers get with IAM authentication, where the connector supplies a token instead. */
    static final String IAM_PASSWORD_PLACEHOLDER = "unused-with-iam-authentication";

    private CloudSqlTarget()
    {
    }

    /** Returns one line per problem of the connection's settings, which {@link #target} refuses. */
    public static List<String> problems(ConnectionSpec.CloudSql spec)
    {
        return problems(spec, true);
    }

    /**
     * Returns one line per problem of the connection's settings.
     *
     * @param signInModeKnown false when the caller does not know whether the connection signs in with IAM or with a password, as an offline check without
     *     passwords; the checks that depend on the sign-in mode are then skipped
     */
    public static List<String> problems(ConnectionSpec.CloudSql spec, boolean signInModeKnown)
    {
        List<String> problems = new ArrayList<>();
        String prefix = "Connection " + spec.name() + ": ";
        if (!INSTANCE.matcher(spec.instance()).matches()) {
            problems.add(prefix + "the Cloud SQL instance '" + spec.instance() + "' is not project:region:instance");
        }
        String database = spec.database();
        if (spec.engine() == Engine.POSTGRESQL && (database == null || database.isBlank())) {
            problems.add(prefix + "a PostgreSQL connection through Cloud SQL needs a database, because a PostgreSQL connection is to one database");
        }
        String impersonated = spec.impersonateServiceAccount();
        if (signInModeKnown && impersonated != null && !spec.iamAuthentication()) {
            problems.add(prefix + "impersonating a service account needs IAM authentication; remove the password");
        }
        if (impersonated != null && !impersonated.endsWith(GOOGLE_ACCOUNT_DOMAIN)) {
            problems.add(prefix + "the account to impersonate must be a service account e-mail ending with " + GOOGLE_ACCOUNT_DOMAIN + ", not '" + impersonated + "'");
        }
        if (signInModeKnown && !spec.iamAuthentication() && spec.username() == null) {
            problems.add(prefix + "a connection that signs in with a password needs a username");
        }
        String user = spec.username();
        if (signInModeKnown && spec.iamAuthentication() && user != null) {
            problems.addAll(iamUserProblems(spec, user, prefix));
        }
        return problems;
    }

    private static List<String> iamUserProblems(ConnectionSpec.CloudSql spec, String user, String prefix)
    {
        String impersonated = spec.impersonateServiceAccount();
        if (impersonated != null && impersonated.endsWith(GOOGLE_ACCOUNT_DOMAIN)) {
            String expected = iamUserName(spec.engine(), impersonated.toLowerCase(Locale.ROOT));
            return user.equals(expected) ? List.of() : List.of(prefix + "with impersonation the database user is the impersonated account, so the user name must be '" + expected
                + "', not '" + user + "'");
        }
        if (!user.equals(user.toLowerCase(Locale.ROOT))) {
            return List.of(prefix + "Cloud SQL names IAM users in lowercase, so use '" + user.toLowerCase(Locale.ROOT) + "', not '" + user + "'");
        }
        if (spec.engine() == Engine.MYSQL && user.contains("@")) {
            return List.of(prefix + "Cloud SQL for MySQL names an IAM user by the part of the e-mail before @, so use '" + iamUserName(Engine.MYSQL, user) + "'");
        }
        if (spec.engine() == Engine.POSTGRESQL && user.endsWith(GOOGLE_ACCOUNT_DOMAIN)) {
            return List.of(prefix + "Cloud SQL for PostgreSQL names a service account without " + GOOGLE_ACCOUNT_DOMAIN + ", so use '" + iamUserName(Engine.POSTGRESQL, user) + "'");
        }
        if (spec.engine() == Engine.POSTGRESQL && !user.contains("@")) {
            return List.of(prefix + "Cloud SQL for PostgreSQL names an IAM user by the full e-mail of a person, or the e-mail of a service account without "
                + GOOGLE_ACCOUNT_DOMAIN + ", not '" + user + "'");
        }
        return List.of();
    }

    /** The database user name Cloud SQL gives an IAM account: on MySQL the part before {@code @}, on PostgreSQL a service account without its suffix. */
    static String iamUserName(Engine engine, String email)
    {
        return switch (engine) {
            case MYSQL -> email.contains("@") ? email.substring(0, email.indexOf('@')) : email;
            case POSTGRESQL -> email.endsWith(GOOGLE_ACCOUNT_DOMAIN) ? email.substring(0, email.length() - GOOGLE_ACCOUNT_DOMAIN.length()) : email;
        };
    }

    /**
     * Returns the JDBC URL, {@code jdbc:mysql:///<database>} or {@code jdbc:postgresql:///<database>}, where the host is the connector's business, and the
     * driver properties, the user and the password included.
     *
     * @throws ConnectionException with every line of {@link #problems}
     */
    static JdbcTarget target(ConnectionSpec.CloudSql spec)
    {
        List<String> problems = problems(spec);
        if (!problems.isEmpty()) {
            throw new ConnectionException(String.join("\n", problems));
        }
        String database = spec.database();
        String url = spec.engine().urlPrefix() + "///" + (database == null ? "" : database);
        Properties properties = new Properties();
        properties.setProperty("socketFactory", spec.engine().cloudSqlSocketFactory());
        properties.setProperty("cloudSqlInstance", spec.instance());
        properties.setProperty("cloudSqlRefreshStrategy", "lazy");
        String user = spec.username();
        if (user == null) {
            throw new IllegalStateException("Connection " + spec.name() + ": the IAM user name was not derived before connecting");
        }
        properties.setProperty("user", user);
        Secret password = spec.password();
        if (password == null) {
            properties.setProperty("enableIamAuth", "true");
            properties.setProperty("password", IAM_PASSWORD_PLACEHOLDER);
        } else {
            properties.setProperty("password", password.reveal());
        }
        ConnectionSpec.IpType ipType = spec.ipType();
        if (ipType != null) {
            properties.setProperty("ipTypes", ipType.name());
        }
        Path credentialsFile = spec.credentialsFile();
        if (credentialsFile != null) {
            properties.setProperty("cloudSqlGoogleCredentialsPath", credentialsFile.toString());
        }
        String impersonated = spec.impersonateServiceAccount();
        if (impersonated != null) {
            properties.setProperty("cloudSqlTargetPrincipal", impersonated);
        }
        switch (spec.engine()) {
            case MYSQL -> properties.setProperty("sslMode", "DISABLED");
            case POSTGRESQL -> properties.setProperty("sslmode", "disable");
        }
        return new JdbcTarget(url, properties);
    }
}
