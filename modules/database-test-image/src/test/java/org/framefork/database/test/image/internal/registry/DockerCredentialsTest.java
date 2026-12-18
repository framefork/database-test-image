package org.framefork.database.test.image.internal.registry;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The lookup order of Docker's credentials, with configurations in temporary directories and fake helper programs. No test reads the real
 * {@code ~/.docker}: each names its own {@code DOCKER_CONFIG} or {@code HOME}.
 */
class DockerCredentialsTest
{

    private static final ImageRepository REPOSITORY = ImageRepository.parse("registry.example.com/team/shop");

    @TempDir
    Path temp;

    @Test
    void anAuthsEntryGivesItsUserAndPassword() throws IOException
    {
        Map<String, String> environment = config("""
            {"auths": {"https://registry.example.com/v1/": {"auth": "%s"}}}
            """.formatted(base64("reader:pa:ss")));

        RegistryCredential credential = DockerCredentials.lookup(REPOSITORY, environment).orElseThrow();
        assertThat(credential.username()).isEqualTo("reader");
        assertThat(credential.secret().reveal()).isEqualTo("pa:ss");
        assertThat(credential.identityToken()).isFalse();
        assertThat(credential.toString()).doesNotContain("pa:ss");
    }

    @Test
    void anIdentityTokenIsMarked() throws IOException
    {
        Map<String, String> environment = config("""
            {"auths": {"registry.example.com": {"auth": "", "identitytoken": "refresh-me"}}}
            """);

        RegistryCredential credential = DockerCredentials.lookup(REPOSITORY, environment).orElseThrow();
        assertThat(credential.identityToken()).isTrue();
        assertThat(credential.secret().reveal()).isEqualTo("refresh-me");
    }

    @Test
    void aRegistryHelperWinsOverTheStoreWhichWinsOverAuths() throws IOException
    {
        helper("registry", "registry-user", "registry-secret");
        helper("store", "store-user", "store-secret");
        String auths = "\"auths\": {\"registry.example.com\": {\"auth\": \"" + base64("file-user:file-secret") + "\"}}";

        Map<String, String> all = config("{\"credHelpers\": {\"registry.example.com\": \"registry\"}, \"credsStore\": \"store\", " + auths + "}");
        assertThat(DockerCredentials.lookup(REPOSITORY, all).orElseThrow().username()).isEqualTo("registry-user");

        Map<String, String> storeAndAuths = config("{\"credHelpers\": {\"other.example.com\": \"registry\"}, \"credsStore\": \"store\", " + auths + "}");
        RegistryCredential fromStore = DockerCredentials.lookup(REPOSITORY, storeAndAuths).orElseThrow();
        assertThat(fromStore.username()).isEqualTo("store-user");
        assertThat(fromStore.secret().reveal()).isEqualTo("store-secret");
        assertThat(Files.readString(temp.resolve("store.stdin"))).as("the helper gets the registry on its standard input").isEqualTo("registry.example.com");
        assertThat(Files.readString(temp.resolve("store.args"))).isEqualTo("get\n");

        Map<String, String> authsOnly = config("{" + auths + "}");
        assertThat(DockerCredentials.lookup(REPOSITORY, authsOnly).orElseThrow().username()).isEqualTo("file-user");
    }

    @Test
    void theEnvironmentConfigurationComesFirstAndTheFileAfterIt() throws IOException
    {
        Map<String, String> environment = config("{\"auths\": {\"registry.example.com\": {\"auth\": \"" + base64("file-user:x") + "\"}}}");
        environment.put("DOCKER_AUTH_CONFIG", "{\"auths\": {\"registry.example.com\": {\"auth\": \"" + base64("env-user:y") + "\"}}}");
        assertThat(DockerCredentials.lookup(REPOSITORY, environment).orElseThrow().username()).isEqualTo("env-user");

        environment.put("DOCKER_AUTH_CONFIG", "{\"auths\": {\"other.example.com\": {\"auth\": \"" + base64("env-user:y") + "\"}}}");
        assertThat(DockerCredentials.lookup(REPOSITORY, environment).orElseThrow().username()).isEqualTo("file-user");
    }

    @Test
    void withoutDockerConfigTheFileIsInTheHomeDirectory() throws IOException
    {
        Path home = Files.createDirectories(temp.resolve("home"));
        Files.createDirectories(home.resolve(".docker"));
        Files.writeString(home.resolve(".docker/config.json"), "{\"auths\": {\"registry.example.com\": {\"auth\": \"" + base64("home-user:z") + "\"}}}");

        assertThat(DockerCredentials.lookup(REPOSITORY, Map.of("HOME", home.toString())).orElseThrow().username()).isEqualTo("home-user");
        assertThat(DockerCredentials.lookup(REPOSITORY, Map.of("HOME", temp.resolve("nobody").toString()))).isEmpty();
    }

    @Test
    void dockerHubTakesItsCredentialFromTheIndexKey() throws IOException
    {
        helper("hub", "hub-user", "hub-secret");
        Map<String, String> environment = config("{\"credHelpers\": {\"https://index.docker.io/v1/\": \"hub\"}}");

        assertThat(DockerCredentials.lookup(ImageRepository.parse("team/shop"), environment).orElseThrow().username()).isEqualTo("hub-user");
        assertThat(Files.readString(temp.resolve("hub.stdin"))).isEqualTo("https://index.docker.io/v1/");
        assertThat(DockerCredentials.lookup(REPOSITORY, environment)).isEmpty();
    }

    @Test
    void aHelperThatDoesNotKnowTheRegistryGivesNoCredential() throws IOException
    {
        script("docker-credential-empty", "cat > /dev/null\necho 'credentials not found in native keychain'\nexit 1\n");
        Map<String, String> environment = config("{\"credsStore\": \"empty\", \"auths\": {\"registry.example.com\": {\"auth\": \"" + base64("file-user:x") + "\"}}}");

        assertThat(DockerCredentials.lookup(REPOSITORY, environment)).isEqualTo(Optional.empty());
    }

    @Test
    void aHelperThatAnswersWithoutReadingItsInputStillCounts() throws IOException
    {
        script("docker-credential-eager", "echo '{\"Username\": \"eager-user\", \"Secret\": \"eager-secret\"}'\n");
        Optional<RegistryCredential> credential = DockerCredentials.lookup(REPOSITORY, config("{\"credsStore\": \"eager\"}"));

        assertThat(credential).map(RegistryCredential::username).contains("eager-user");
    }

    @Test
    void aFailingOrMissingHelperFailsWithoutTheSecret() throws IOException
    {
        script("docker-credential-broken", "cat > /dev/null\necho '{\"Secret\": \"stdout-secret\"}'\necho 'keychain locked' >&2\nexit 3\n");
        assertThatThrownBy(() -> DockerCredentials.lookup(REPOSITORY, config("{\"credsStore\": \"broken\"}")))
            .isInstanceOf(RegistryException.class)
            .hasMessage("The credential helper docker-credential-broken failed with exit code 3: keychain locked")
            .hasMessageNotContaining("stdout-secret");

        assertThatThrownBy(() -> DockerCredentials.lookup(REPOSITORY, config("{\"credsStore\": \"absent\"}")))
            .hasMessage("The Docker configuration names the credential helper absent, but docker-credential-absent is not on the PATH");

        assertThatThrownBy(() -> DockerCredentials.lookup(REPOSITORY, config("{\"credsStore\": \"../../bin/sh\"}")))
            .hasMessageContaining("which is not a program name");

        script("docker-credential-garbled", "cat > /dev/null\necho '{\"Username\": \"u\", \"Secret\": \"top-secret'\n");
        assertThatThrownBy(() -> DockerCredentials.lookup(REPOSITORY, config("{\"credsStore\": \"garbled\"}")))
            .hasMessage("The credential helper docker-credential-garbled did not print valid JSON")
            .hasMessageNotContaining("top-secret");

        assertThatThrownBy(() -> DockerCredentials.lookup(REPOSITORY, config("{\"auths\": ")))
            .hasMessageEndingWith("config.json is not valid JSON");
    }

    /** An environment whose {@code DOCKER_CONFIG} holds this configuration and whose {@code PATH} holds the fake helpers. */
    private Map<String, String> config(String json) throws IOException
    {
        Path directory = Files.createDirectories(temp.resolve("config"));
        Files.writeString(directory.resolve("config.json"), json);
        Map<String, String> environment = new HashMap<>();
        environment.put("DOCKER_CONFIG", directory.toString());
        environment.put("PATH", temp.resolve("bin") + ":/usr/bin:/bin");
        return environment;
    }

    /** A helper that records its arguments and its input, and prints a credential. */
    private void helper(String name, String username, String secret) throws IOException
    {
        script("docker-credential-" + name, """
            printf '%%s\\n' "$@" > '%s'
            cat > '%s'
            printf '{"ServerURL": "x", "Username": "%s", "Secret": "%s"}\\n'
            """.formatted(temp.resolve(name + ".args"), temp.resolve(name + ".stdin"), username, secret));
    }

    private void script(String name, String body) throws IOException
    {
        Path bin = Files.createDirectories(temp.resolve("bin"));
        Path file = bin.resolve(name);
        Files.writeString(file, "#!/bin/sh\n" + body, StandardCharsets.UTF_8);
        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rwxr-xr-x"));
    }

    private static String base64(String text)
    {
        return Base64.getEncoder().encodeToString(text.getBytes(StandardCharsets.UTF_8));
    }
}
