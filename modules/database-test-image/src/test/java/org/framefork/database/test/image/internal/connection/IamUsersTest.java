package org.framefork.database.test.image.internal.connection;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/** Every identity here is a fake; nothing asks Google. */
class IamUsersTest
{

    private static final String INSTANCE = "example-project:europe-west1:shop";

    private final List<String> log = new ArrayList<>();

    private final List<@Nullable Path> lookedUp = new ArrayList<>();

    @Test
    void aPersonIsTheirEmailOnPostgresAndThePartBeforeTheAtOnMysql()
    {
        IamIdentity person = identity("Jane.Doe@example.com");

        assertThat(IamUsers.withUser(spec(Engine.MYSQL, null, null, null), person, log::add).username()).isEqualTo("jane.doe");
        assertThat(IamUsers.withUser(spec(Engine.POSTGRESQL, null, null, null), person, log::add).username()).isEqualTo("jane.doe@example.com");
        assertThat(log).containsExactly(
            "Connection shop: signs in as the IAM user jane.doe, derived from the fake credentials",
            "Connection shop: signs in as the IAM user jane.doe@example.com, derived from the fake credentials");
    }

    @Test
    void aServiceAccountLosesItsDomainOnPostgres()
    {
        IamIdentity account = identity("reader@example-project.iam.gserviceaccount.com");

        assertThat(IamUsers.withUser(spec(Engine.MYSQL, null, null, null), account, log::add).username()).isEqualTo("reader");
        assertThat(IamUsers.withUser(spec(Engine.POSTGRESQL, null, null, null), account, log::add).username()).isEqualTo("reader@example-project.iam");
    }

    @Test
    void theCredentialsFileOfTheConnectionIsLookedUp()
    {
        Path file = Path.of("/keys/reader.json");

        IamUsers.withUser(spec(Engine.MYSQL, null, file, null), identity("reader@example-project.iam.gserviceaccount.com"), log::add);

        assertThat(lookedUp).containsExactly(file);
    }

    @Test
    void withImpersonationTheUserIsTheImpersonatedAccountWithoutALookup()
    {
        ConnectionSpec.CloudSql spec = spec(Engine.POSTGRESQL, null, null, "ci@example-project.iam.gserviceaccount.com");

        assertThat(IamUsers.withUser(spec, identity("someone@example.com"), log::add).username()).isEqualTo("ci@example-project.iam");
        assertThat(lookedUp).isEmpty();
        assertThat(log).containsExactly("Connection shop: signs in as the IAM user ci@example-project.iam, derived from the impersonated service account");
    }

    @Test
    void aGivenUserNameAndAPasswordConnectionAreLeftAsTheyAre()
    {
        ConnectionSpec.CloudSql named = spec(Engine.MYSQL, "reader", null, null);
        ConnectionSpec.CloudSql withPassword = new ConnectionSpec.CloudSql("shop", Engine.MYSQL, INSTANCE, null, null, null, null, new Secret("s3cr3t-control"), null,
            Timeouts.DEFAULTS);

        assertThat(IamUsers.withUser(named, identity("someone@example.com"), log::add)).isSameAs(named);
        assertThat(IamUsers.withUser(withPassword, identity("someone@example.com"), log::add)).isSameAs(withPassword);
        assertThat(lookedUp).isEmpty();
        assertThat(log).isEmpty();
    }

    @Test
    void aFailedLookupNamesTheConnectionWhatWasTriedAndTheWayOut()
    {
        IamIdentity none = credentialsFile -> {
            throw new ConnectionException("the file /nonexistent/google.json that GOOGLE_APPLICATION_CREDENTIALS names does not exist");
        };

        assertThatThrownBy(() -> IamUsers.withUser(spec(Engine.MYSQL, null, null, null), none, log::add))
            .isInstanceOf(ConnectionException.class)
            .hasMessage("Connection shop: the connection names no user, and the Google account of its IAM authentication cannot be found: the file"
                + " /nonexistent/google.json that GOOGLE_APPLICATION_CREDENTIALS names does not exist. Set the connection's username to skip this lookup");
    }

    private IamIdentity identity(String email)
    {
        return credentialsFile -> {
            lookedUp.add(credentialsFile);
            return new IamIdentity.Identity(email, "the fake credentials");
        };
    }

    private static ConnectionSpec.CloudSql spec(Engine engine, @Nullable String username, @Nullable Path credentialsFile, @Nullable String impersonate)
    {
        return new ConnectionSpec.CloudSql("shop", engine, INSTANCE, username, null, credentialsFile, impersonate, null, engine == Engine.POSTGRESQL ? "shop" : null,
            Timeouts.DEFAULTS);
    }
}
