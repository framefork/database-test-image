package org.framefork.database.test.image.internal.connection;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import java.util.Map;
import java.util.Properties;
import org.framefork.database.test.image.internal.connection.ConnectionSpec.CloudSql;
import org.framefork.database.test.image.internal.connection.ConnectionSpec.IpType;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

class CloudSqlTargetTest
{

    private static final String INSTANCE = "example-project:europe-west1:shop";

    @Test
    void mysqlWithIamAuthentication()
    {
        CloudSql spec = mysql("reader", IpType.PRIVATE, null, null, null, null);

        assertThat(CloudSqlTarget.target(spec).url()).isEqualTo("jdbc:mysql:///");
        assertThat(map(CloudSqlTarget.target(spec).properties())).containsExactlyInAnyOrderEntriesOf(Map.of(
            "socketFactory", "com.google.cloud.sql.mysql.SocketFactory",
            "cloudSqlInstance", INSTANCE,
            "cloudSqlRefreshStrategy", "lazy",
            "enableIamAuth", "true",
            "user", "reader",
            "password", CloudSqlTarget.IAM_PASSWORD_PLACEHOLDER,
            "ipTypes", "PRIVATE",
            "sslMode", "DISABLED"));
    }

    @Test
    void mysqlWithAPasswordADatabaseAndACredentialsFile()
    {
        CloudSql spec = mysql("reader", IpType.PUBLIC, Path.of("/keys/reader.json"), null, new Secret("s3cr3t-control"), "shop");

        assertThat(CloudSqlTarget.target(spec).url()).isEqualTo("jdbc:mysql:///shop");
        assertThat(map(CloudSqlTarget.target(spec).properties())).containsExactlyInAnyOrderEntriesOf(Map.of(
            "socketFactory", "com.google.cloud.sql.mysql.SocketFactory",
            "cloudSqlInstance", INSTANCE,
            "cloudSqlRefreshStrategy", "lazy",
            "user", "reader",
            "password", "s3cr3t-control",
            "ipTypes", "PUBLIC",
            "cloudSqlGoogleCredentialsPath", "/keys/reader.json",
            "sslMode", "DISABLED"));
        assertThat(spec.toString()).doesNotContain("s3cr3t-control");
    }

    @Test
    void postgresWithAnImpersonatedServiceAccount()
    {
        CloudSql spec = new CloudSql("billing", Engine.POSTGRESQL, INSTANCE, "reader@example-project.iam", IpType.PSC, null,
            "reader@example-project.iam.gserviceaccount.com", null, "billing", Timeouts.DEFAULTS);

        assertThat(CloudSqlTarget.target(spec).url()).isEqualTo("jdbc:postgresql:///billing");
        assertThat(map(CloudSqlTarget.target(spec).properties())).containsExactlyInAnyOrderEntriesOf(Map.of(
            "socketFactory", "com.google.cloud.sql.postgres.SocketFactory",
            "cloudSqlInstance", INSTANCE,
            "cloudSqlRefreshStrategy", "lazy",
            "enableIamAuth", "true",
            "user", "reader@example-project.iam",
            "password", CloudSqlTarget.IAM_PASSWORD_PLACEHOLDER,
            "ipTypes", "PSC",
            "cloudSqlTargetPrincipal", "reader@example-project.iam.gserviceaccount.com",
            "sslmode", "disable"));
    }

    @Test
    void checksTheFormOfIamUserNamesPerEngine()
    {
        assertThat(CloudSqlTarget.problems(mysql("jane.doe@example.com", null, null, null, null, null)))
            .containsExactly("Connection shop: Cloud SQL for MySQL names an IAM user by the part of the e-mail before @, so use 'jane.doe'");
        assertThat(CloudSqlTarget.problems(mysql("Reader", null, null, null, null, null)))
            .containsExactly("Connection shop: Cloud SQL names IAM users in lowercase, so use 'reader', not 'Reader'");
        assertThat(CloudSqlTarget.problems(mysql("Reader", null, null, null, new Secret("x"), null))).isEmpty();
        assertThat(CloudSqlTarget.problems(postgres("jane.doe@example.com", null, null))).isEmpty();
        assertThat(CloudSqlTarget.problems(postgres("reader@example-project.iam", null, null))).isEmpty();
        assertThat(CloudSqlTarget.problems(postgres("reader@example-project.iam.gserviceaccount.com", null, null))).containsExactly(
            "Connection billing: Cloud SQL for PostgreSQL names a service account without .gserviceaccount.com, so use 'reader@example-project.iam'");
        assertThat(CloudSqlTarget.problems(postgres("reader", null, null))).containsExactly(
            "Connection billing: Cloud SQL for PostgreSQL names an IAM user by the full e-mail of a person, or the e-mail of a service account without"
                + " .gserviceaccount.com, not 'reader'");
        assertThat(CloudSqlTarget.problems(postgres("reader", null, new Secret("x")))).isEmpty();
    }

    @Test
    void onlyAPasswordConnectionNeedsAUserName()
    {
        assertThat(CloudSqlTarget.problems(mysql(null, null, null, null, null, null))).isEmpty();
        assertThat(CloudSqlTarget.problems(mysql(null, null, null, "reader@example-project.iam.gserviceaccount.com", null, null))).isEmpty();
        assertThat(CloudSqlTarget.problems(mysql(null, null, null, null, new Secret("x"), null)))
            .containsExactly("Connection shop: a connection that signs in with a password needs a username");
        assertThat(CloudSqlTarget.problems(mysql(null, null, null, null, new Secret("x"), null), false)).isEmpty();
        assertThatThrownBy(() -> CloudSqlTarget.target(mysql(null, null, null, null, null, null)))
            .isInstanceOf(IllegalStateException.class)
            .hasMessage("Connection shop: the IAM user name was not derived before connecting");
    }

    @Test
    void theImpersonatedAccountIsTheDatabaseUser()
    {
        String account = "reader@example-project.iam.gserviceaccount.com";

        assertThat(CloudSqlTarget.problems(mysql("reader", null, null, account, null, null))).isEmpty();
        assertThat(CloudSqlTarget.problems(mysql("someone", null, null, account, null, null))).containsExactly(
            "Connection shop: with impersonation the database user is the impersonated account, so the user name must be 'reader', not 'someone'");
        assertThat(CloudSqlTarget.problems(mysql("reader", null, null, "reader@example.com", null, null))).containsExactly(
            "Connection shop: the account to impersonate must be a service account e-mail ending with .gserviceaccount.com, not 'reader@example.com'");
    }

    @Test
    void refusesAPasswordWithImpersonationAPostgresConnectionWithoutADatabaseAndAnInvalidInstance()
    {
        CloudSql passwordAndImpersonation = mysql("reader", null, null, "reader@example-project.iam.gserviceaccount.com", new Secret("s3cr3t-control"), null);
        CloudSql noDatabase = new CloudSql("billing", Engine.POSTGRESQL, "shop", "reader", null, null, null, new Secret("x"), null, Timeouts.DEFAULTS);

        assertThat(CloudSqlTarget.problems(passwordAndImpersonation))
            .containsExactly("Connection shop: impersonating a service account needs IAM authentication; remove the password");
        assertThat(CloudSqlTarget.problems(noDatabase)).containsExactly(
            "Connection billing: the Cloud SQL instance 'shop' is not project:region:instance",
            "Connection billing: a PostgreSQL connection through Cloud SQL needs a database, because a PostgreSQL connection is to one database");
        assertThatThrownBy(() -> CloudSqlTarget.target(passwordAndImpersonation))
            .isInstanceOf(ConnectionException.class)
            .hasMessageNotContaining("s3cr3t-control");
        assertThat(CloudSqlTarget.problems(new CloudSql("shop", Engine.MYSQL, "domain.example:project:region:instance", "reader", null, null, null, null, null,
            Timeouts.DEFAULTS))).isEmpty();
    }

    @Test
    void readsTheIpType()
    {
        assertThat(IpType.parse("private")).isEqualTo(IpType.PRIVATE);
        assertThat(IpType.parse("PSC")).isEqualTo(IpType.PSC);
        assertThatThrownBy(() -> IpType.parse("internal")).hasMessage("The IP type 'internal' is none of public, private, psc");
    }

    private static CloudSql mysql(@Nullable String user, @Nullable IpType ipType, @Nullable Path credentials, @Nullable String impersonate, @Nullable Secret password,
        @Nullable String database)
    {
        return new CloudSql("shop", Engine.MYSQL, INSTANCE, user, ipType, credentials, impersonate, password, database, Timeouts.DEFAULTS);
    }

    private static CloudSql postgres(String user, @Nullable String impersonate, @Nullable Secret password)
    {
        return new CloudSql("billing", Engine.POSTGRESQL, INSTANCE, user, null, null, impersonate, password, "billing", Timeouts.DEFAULTS);
    }

    private static Map<Object, Object> map(Properties properties)
    {
        return Map.copyOf(properties);
    }
}
