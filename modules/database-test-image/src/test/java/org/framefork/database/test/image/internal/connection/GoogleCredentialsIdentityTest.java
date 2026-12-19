package org.framefork.database.test.image.internal.connection;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Every test gives the identity a fake in place of Google, which fails the test when it is asked unexpectedly. No test reaches Google. */
class GoogleCredentialsIdentityTest
{

    @TempDir
    Path temp;

    private final List<String> askedFor = new ArrayList<>();

    private final GoogleCredentialsIdentity.UserAccounts fakeGoogle = (clientId, clientSecret, refreshToken) -> {
        askedFor.add(clientId + " " + refreshToken);
        return "Jane.Doe@example.com";
    };

    @Test
    void aServiceAccountKeyNamesItsAccount() throws IOException
    {
        Path key = Files.writeString(temp.resolve("key.json"), """
            {"type": "service_account", "client_email": "reader@example-project.iam.gserviceaccount.com", "private_key": "not a key"}
            """);

        IamIdentity.Identity identity = identity(Map.of()).find(key);

        assertThat(identity).isEqualTo(new IamIdentity.Identity("reader@example-project.iam.gserviceaccount.com", "the credentials file " + key));
        assertThat(askedFor).isEmpty();
    }

    /** The real files name the URL with a key of their own; the identity reads any top-level value that has the form of the URL. */
    @Test
    void impersonatedAndExternalCredentialsNameTheServiceAccountTheyActAs() throws IOException
    {
        Path impersonated = Files.writeString(temp.resolve("impersonated.json"), """
            {"type": "impersonated_service_account",
             "impersonation_url": "https://iamcredentials.googleapis.com/v1/projects/-/serviceAccounts/reader@example-project.iam.gserviceaccount.com:generateAccessToken"}
            """);
        Path external = Files.writeString(temp.resolve("external.json"), """
            {"type": "external_account",
             "impersonation_url": "https://iamcredentials.googleapis.com/v1/projects/-/serviceAccounts/ci%40example-project.iam.gserviceaccount.com:generateAccessToken"}
            """);

        assertThat(identity(Map.of()).find(impersonated).email()).isEqualTo("reader@example-project.iam.gserviceaccount.com");
        assertThat(identity(Map.of()).find(external).email()).isEqualTo("ci@example-project.iam.gserviceaccount.com");
        assertThat(askedFor).isEmpty();
    }

    @Test
    void aPersonsCredentialsAskGoogleForTheAccount() throws IOException
    {
        Path user = Files.writeString(temp.resolve("user.json"), """
            {"type": "authorized_user", "client_id": "client", "client_secret": "secret", "refresh_token": "refresh"}
            """);

        assertThat(identity(Map.of()).find(user).email()).isEqualTo("Jane.Doe@example.com");
        assertThat(askedFor).containsExactly("client refresh");
    }

    @Test
    void theApplicationDefaultCredentialsAreTheVariableElseTheFileOfGcloud() throws IOException
    {
        Path variable = Files.writeString(temp.resolve("variable.json"), """
            {"type": "service_account", "client_email": "variable@example-project.iam.gserviceaccount.com"}
            """);
        Path gcloud = Files.createDirectories(temp.resolve("home/.config/gcloud"));
        Files.writeString(gcloud.resolve("application_default_credentials.json"), """
            {"type": "service_account", "client_email": "gcloud@example-project.iam.gserviceaccount.com"}
            """);
        Path otherConfig = Files.createDirectories(temp.resolve("other-gcloud"));
        Files.writeString(otherConfig.resolve("application_default_credentials.json"), """
            {"type": "service_account", "client_email": "other@example-project.iam.gserviceaccount.com"}
            """);

        assertThat(identity(Map.of("GOOGLE_APPLICATION_CREDENTIALS", variable.toString())).find(null))
            .isEqualTo(new IamIdentity.Identity("variable@example-project.iam.gserviceaccount.com", "the file " + variable + " that GOOGLE_APPLICATION_CREDENTIALS names"));
        assertThat(identity(Map.of()).find(null).email()).isEqualTo("gcloud@example-project.iam.gserviceaccount.com");
        assertThat(identity(Map.of("CLOUDSDK_CONFIG", otherConfig.toString())).find(null).email()).isEqualTo("other@example-project.iam.gserviceaccount.com");
    }

    /** As in every test run of this repository: the variable names a file that does not exist, so nothing falls back to the machine's credentials. */
    @Test
    void aMissingFileIsNotFound()
    {
        Path missing = temp.resolve("no-google-credentials.json");

        assertThatThrownBy(() -> identity(Map.of("GOOGLE_APPLICATION_CREDENTIALS", missing.toString())).find(null))
            .isInstanceOf(ConnectionException.class)
            .hasMessage("the file " + missing + " that GOOGLE_APPLICATION_CREDENTIALS names does not exist");
        assertThatThrownBy(() -> identity(Map.of()).find(null))
            .isInstanceOf(ConnectionException.class)
            .hasMessage("the application default credentials of gcloud, " + temp.resolve("home/.config/gcloud/application_default_credentials.json") + " does not exist");
        assertThat(askedFor).isEmpty();
    }

    @Test
    void aFileWithoutAnAccountIsRefused() throws IOException
    {
        Path invalid = Files.writeString(temp.resolve("invalid.json"), "not json {");
        Path unknown = Files.writeString(temp.resolve("unknown.json"), "{\"type\": \"gdch_service_account\"}");
        Path personWithoutToken = Files.writeString(temp.resolve("person.json"), "{\"type\": \"authorized_user\", \"client_id\": \"client\"}");

        assertThatThrownBy(() -> identity(Map.of()).find(invalid)).hasMessage("the credentials file " + invalid + " is no Google credentials file");
        assertThatThrownBy(() -> identity(Map.of()).find(unknown))
            .hasMessage("the credentials file " + unknown + " names no account e-mail (credentials type 'gdch_service_account')");
        assertThatThrownBy(() -> identity(Map.of()).find(personWithoutToken))
            .hasMessage("the credentials file " + personWithoutToken + " names no account e-mail (credentials type 'authorized_user')");
        assertThat(askedFor).isEmpty();
    }

    @Test
    void aFailedQuestionToGoogleNamesTheFile() throws IOException
    {
        Path user = Files.writeString(temp.resolve("user.json"), """
            {"type": "authorized_user", "client_id": "client", "client_secret": "secret", "refresh_token": "refresh"}
            """);
        GoogleCredentialsIdentity failing = new GoogleCredentialsIdentity(Map.of(), temp.resolve("home"), (clientId, clientSecret, refreshToken) -> {
            throw new IOException("the token endpoint answered with the status 400");
        });

        assertThatThrownBy(() -> failing.find(user))
            .isInstanceOf(ConnectionException.class)
            .hasMessage("cannot ask Google for the account of the credentials file " + user + ": the token endpoint answered with the status 400");
    }

    private GoogleCredentialsIdentity identity(Map<String, String> environment)
    {
        return new GoogleCredentialsIdentity(environment, temp.resolve("home"), fakeGoogle);
    }
}
