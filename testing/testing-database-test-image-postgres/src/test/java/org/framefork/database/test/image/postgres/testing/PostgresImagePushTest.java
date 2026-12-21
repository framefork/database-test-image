package org.framefork.database.test.image.postgres.testing;

import static org.assertj.core.api.Assertions.assertThat;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.framefork.database.test.image.internal.connection.Engine;
import org.framefork.database.test.image.internal.image.BakeMode;
import org.framefork.database.test.image.internal.image.ContentHash;
import org.framefork.database.test.image.internal.image.DockerCli;
import org.framefork.database.test.image.internal.image.GeneratedScripts;
import org.framefork.database.test.image.internal.image.ImageCredentials;
import org.framefork.database.test.image.internal.image.ImageReuse;
import org.framefork.database.test.image.internal.image.ImageSpec;
import org.framefork.database.test.image.internal.image.PushImageBuild;
import org.framefork.database.test.image.internal.image.WorkingDirectory;
import org.framefork.database.test.image.internal.registry.ImageRepository;
import org.framefork.database.test.image.internal.schema.BuildLog;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.io.TempDir;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.images.builder.Transferable;
import org.testcontainers.utility.DockerImageName;

/**
 * Pushes a PostgreSQL image to a throwaway registry on localhost with Basic authentication, and finds it again by its content hash.
 *
 * <p>Docker runs with a {@code DOCKER_CONFIG} of the test's own, which holds the registry's credential. The push uses the {@code default} builder, because
 * the library's {@code docker-container} builder runs privileged; so the image is an {@code init-scripts} one, whose Dockerfile has no step that would run
 * the arm64 platform on an amd64 host.
 *
 * <p>The {@code default} builder builds several platforms only when Docker uses the containerd image store. Without it, the test pushes the host's platform
 * alone; {@link ContainerBuilderPushTest} covers the multi-platform push through the library's own builder on every setup.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class PostgresImagePushTest
{

    private static final String USER = "pusher";

    private static final String PASSWORD = "registry-test-password";

    /** {@code pusher:registry-test-password}, as {@code htpasswd -B} writes it. */
    private static final String HTPASSWD = USER + ":$2b$05$WZffMIqUf/OYhoDxgoDjTufGuYYouj518NDvgl4idmUryWZwe/S/S\n";

    private static final List<String> MULTI_PLATFORM = List.of("linux/amd64", "linux/arm64");

    private static final String MANIFEST_TYPES = "application/vnd.oci.image.index.v1+json, application/vnd.docker.distribution.manifest.list.v2+json,"
        + " application/vnd.oci.image.manifest.v1+json, application/vnd.docker.distribution.manifest.v2+json";

    @TempDir
    Path temp;

    private GenericContainer<?> registry;

    private String registryHost;

    private final List<String> images = new ArrayList<>();

    @BeforeAll
    void startRegistry()
    {
        registry = new GenericContainer<>(DockerImageName.parse("registry:2.8.3"))
            .withExposedPorts(5000)
            .withEnv(Map.of("REGISTRY_AUTH", "htpasswd", "REGISTRY_AUTH_HTPASSWD_REALM", "test", "REGISTRY_AUTH_HTPASSWD_PATH", "/auth/htpasswd"))
            .withCopyToContainer(Transferable.of(HTPASSWD), "/auth/htpasswd")
            .withLabel("purpose", "database-test-image-push-test")
            .waitingFor(Wait.forHttp("/v2/").forStatusCode(401));
        registry.start();
        registryHost = "localhost:" + registry.getMappedPort(5000);
    }

    @AfterAll
    void stopRegistry() throws IOException, InterruptedException
    {
        for (String image : images) {
            new ProcessBuilder("docker", "image", "rm", "--force", image).redirectErrorStream(true).start().waitFor();
        }
        registry.stop();
    }

    @Test
    void aPushedImageHasOneManifestPerPlatformAndItsContentIsFoundAgain() throws Exception
    {
        List<String> platforms = defaultBuilderBuildsSeveralPlatforms() ? MULTI_PLATFORM : List.of(hostPlatform());
        Path directory = temp.resolve("image");
        ImageSpec spec = new ImageSpec(Engine.POSTGRESQL, "postgres:18.7", null, platforms, BakeMode.INIT_SCRIPTS, new ImageCredentials("test", "test", "shop", null),
            List.of(), List.of());
        WorkingDirectory.write(directory, spec, new GeneratedScripts("CREATE TABLE public.items (id int PRIMARY KEY);\n", null, null));
        String hash = ContentHash.of(directory, spec);
        ImageRepository repository = ImageRepository.parse(registryHost + "/database-test-image/postgres-push");
        DockerCli docker = new DockerCli("docker", environment(PASSWORD));
        Log log = new Log();

        assertThat(ImageReuse.existingTag(true, repository, hash, docker, log)).as("a repository nobody pushed to has no tags").isEmpty();
        assertThat(log.lines).isEmpty();

        String tag = ContentHash.tag(Instant.parse("2026-12-18T12:00:00Z"), hash);
        String image = repository.name() + ":" + tag;
        images.add(image);
        List<String> output = new ArrayList<>();
        PushImageBuild.build(docker, directory, image, platforms, "default", output::add);
        assertThat(String.join("\n", output)).doesNotContain(PASSWORD);

        assertThat(pushedPlatforms(repository, tag)).as("one manifest per platform, and no attestation manifests").containsExactlyInAnyOrderElementsOf(platforms);

        assertThat(ImageReuse.existingTag(true, repository, hash, docker, log)).contains(tag);
        copyTag(repository, tag, "209912312359-" + hash);
        copyTag(repository, tag, "202001010000-" + hash);
        copyTag(repository, tag, hash);
        assertThat(ImageReuse.existingTag(true, repository, hash, docker, log)).as("the earliest tag wins").contains("202001010000-" + hash);
        assertThat(ImageReuse.existingTag(true, repository, "fedcba987654", docker, log)).isEmpty();

        Log refused = new Log();
        assertThat(ImageReuse.existingTag(true, repository, hash, new DockerCli("docker", environment("wrong-password")), refused)).isEmpty();
        assertThat(refused.lines).singleElement().asString()
            .isEqualTo("warn: Cannot list the tags of " + repository.name() + ", so the image is built: " + registryHost
                + " refuses the credential for the tags of database-test-image/postgres-push (HTTP 401)");
    }

    /** This process's environment with a Docker configuration of the test's own, which logs in to the registry with the password. */
    private Map<String, String> environment(String password) throws IOException
    {
        Path config = Files.createDirectories(temp.resolve("docker-config-" + password));
        Files.writeString(config.resolve("config.json"), "{\"auths\": {\"" + registryHost + "\": {\"auth\": \"" + base64(USER + ":" + password) + "\"}}}");
        Map<String, String> environment = new HashMap<>(System.getenv());
        environment.remove("DOCKER_AUTH_CONFIG");
        environment.put("DOCKER_CONFIG", config.toString());
        return environment;
    }

    /** Whether Docker uses the containerd image store, without which the {@code default} builder refuses a build for several platforms. */
    private static boolean defaultBuilderBuildsSeveralPlatforms() throws IOException, InterruptedException
    {
        return dockerOutput("info", "--format", "{{json .DriverStatus}}").contains("io.containerd.snapshotter.v1");
    }

    private static String hostPlatform() throws IOException, InterruptedException
    {
        return dockerOutput("version", "--format", "{{.Server.Os}}/{{.Server.Arch}}").strip();
    }

    private static String dockerOutput(String... arguments) throws IOException, InterruptedException
    {
        List<String> command = new ArrayList<>(List.of("docker"));
        command.addAll(List.of(arguments));
        Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertThat(process.waitFor()).as(output).isZero();
        return output;
    }

    /** The platforms of the pushed tag: of each manifest in an index, or of the image configuration of a single manifest. */
    private List<String> pushedPlatforms(ImageRepository repository, String tag) throws IOException, InterruptedException
    {
        HttpResponse<String> response = registryRequest(repository, "manifests/" + tag, HttpRequest.newBuilder().header("Accept", MANIFEST_TYPES).GET());
        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        JsonObject manifest = JsonParser.parseString(response.body()).getAsJsonObject();
        List<String> platforms = new ArrayList<>();
        if (manifest.has("manifests")) {
            for (JsonElement entry : manifest.getAsJsonArray("manifests")) {
                platforms.add(platform(entry.getAsJsonObject().getAsJsonObject("platform")));
            }
        } else {
            String digest = manifest.getAsJsonObject("config").get("digest").getAsString();
            HttpResponse<String> config = registryRequest(repository, "blobs/" + digest, HttpRequest.newBuilder().GET());
            assertThat(config.statusCode()).as(config.body()).isEqualTo(200);
            platforms.add(platform(JsonParser.parseString(config.body()).getAsJsonObject()));
        }
        return platforms;
    }

    private static String platform(JsonObject platform)
    {
        return platform.get("os").getAsString() + "/" + platform.get("architecture").getAsString();
    }

    /** Tags the same manifest once more, through the registry API. */
    private void copyTag(ImageRepository repository, String tag, String newTag) throws IOException, InterruptedException
    {
        HttpResponse<String> index = registryRequest(repository, "manifests/" + tag, HttpRequest.newBuilder().header("Accept", MANIFEST_TYPES).GET());
        String contentType = index.headers().firstValue("Content-Type").orElseThrow();
        HttpResponse<String> put = registryRequest(repository, "manifests/" + newTag, HttpRequest.newBuilder()
            .header("Content-Type", contentType)
            .PUT(HttpRequest.BodyPublishers.ofString(index.body(), StandardCharsets.UTF_8)));
        assertThat(put.statusCode()).as(put.body()).isEqualTo(201);
    }

    private HttpResponse<String> registryRequest(ImageRepository repository, String resource, HttpRequest.Builder request) throws IOException, InterruptedException
    {
        try (HttpClient client = HttpClient.newHttpClient()) {
            return client.send(request.uri(URI.create("http://" + registryHost + "/v2/" + repository.path() + "/" + resource))
                .header("Authorization", "Basic " + base64(USER + ":" + PASSWORD))
                .build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        }
    }

    private static String base64(String text)
    {
        return Base64.getEncoder().encodeToString(text.getBytes(StandardCharsets.UTF_8));
    }

    private static final class Log implements BuildLog
    {

        private final List<String> lines = new ArrayList<>();

        @Override
        public void info(String message)
        {
        }

        @Override
        public void warn(String message)
        {
            lines.add("warn: " + message);
        }
    }
}
