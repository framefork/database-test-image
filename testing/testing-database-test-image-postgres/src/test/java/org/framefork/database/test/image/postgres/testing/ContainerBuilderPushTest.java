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
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.framefork.database.test.image.internal.connection.Engine;
import org.framefork.database.test.image.internal.image.BakeMode;
import org.framefork.database.test.image.internal.image.ContentHash;
import org.framefork.database.test.image.internal.image.DockerCli;
import org.framefork.database.test.image.internal.image.GeneratedScripts;
import org.framefork.database.test.image.internal.image.ImageBuildStrategy;
import org.framefork.database.test.image.internal.image.ImageCredentials;
import org.framefork.database.test.image.internal.image.ImageSpec;
import org.framefork.database.test.image.internal.image.PushImageBuild;
import org.framefork.database.test.image.internal.image.WorkingDirectory;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.io.TempDir;

/**
 * Pushes an arm64 data-dir image of each engine through the library's own {@code docker-container} builder, which buildx runs as a privileged container, to
 * a throwaway registry, and removes the builder afterwards. The bake step runs arm64 under the emulators that BuildKit bundles.
 *
 * <p>The builder reaches the registry through a Docker network of the test's own: with rootless Docker, the builder's host network is RootlessKit's, where
 * {@code localhost} is not the registry. The test reads the manifests through the registry's published port. When this host can run arm64, it also starts
 * each image on that platform.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ContainerBuilderPushTest
{

    private final String suffix = UUID.randomUUID().toString().substring(0, 8);

    private final String network = "database-test-image-push-" + suffix;

    private final String registry = "database-test-image-registry-" + suffix;

    private final DockerCli docker = DockerCli.fromProcess();

    private final List<String> created = new ArrayList<>();

    private String publishedRegistry = "";

    @TempDir
    static Path temp;

    @BeforeAll
    void start() throws Exception
    {
        Assumptions.assumeTrue(run("docker", "buildx", "inspect", PushImageBuild.BUILDER).exitCode() != 0,
            "The builder " + PushImageBuild.BUILDER + " exists on this machine; the test creates its own and would remove it");
        succeed("docker", "network", "create", network);
        created.add("network");
        succeed("docker", "run", "--detach", "--name", registry, "--network", network, "--publish", "127.0.0.1::5000", "--label", "purpose=database-test-image-push-test",
            "registry:2.8.3");
        created.add("registry");
        publishedRegistry = succeed("docker", "port", registry, "5000").lines().findFirst().orElseThrow().strip();

        Path config = Files.writeString(temp.resolve("buildkitd.toml"), "[registry.\"" + registry + ":5000\"]\n  http = true\n  insecure = true\n");
        succeed("docker", "buildx", "create", "--name", PushImageBuild.BUILDER, "--driver", "docker-container", "--driver-opt", "network=" + network,
            "--buildkitd-config", config.toString(), "--bootstrap");
        created.add("builder");
    }

    @AfterAll
    void stop() throws Exception
    {
        if (created.contains("builder")) {
            run("docker", "buildx", "rm", "--force", PushImageBuild.BUILDER);
        }
        if (created.contains("registry")) {
            run("docker", "rm", "--force", "--volumes", registry);
        }
        if (created.contains("network")) {
            run("docker", "network", "rm", network);
        }
    }

    @Test
    void aPostgresImageForArm64() throws Exception
    {
        pushAndCheck(Engine.POSTGRESQL, "postgres:18.7", "CREATE TABLE public.items (id int PRIMARY KEY);\nINSERT INTO public.items VALUES (1), (2);\n",
            List.of("psql", "--username=test", "--dbname=shop", "--tuples-only", "--no-align", "--command=SELECT count(*) FROM public.items"));
    }

    @Test
    void aMySqlImageForArm64() throws Exception
    {
        pushAndCheck(Engine.MYSQL, "mysql:8.4.10", "CREATE TABLE shop.items (id int PRIMARY KEY);\nINSERT INTO shop.items VALUES (1), (2);\n",
            List.of("mysql", "--user=test", "--password=test", "--batch", "--skip-column-names", "shop", "--execute=SELECT count(*) FROM shop.items"));
    }

    private void pushAndCheck(Engine engine, String base, String schema, List<String> count) throws Exception
    {
        String name = engine.name().toLowerCase(Locale.ROOT);
        Path directory = temp.resolve("image-" + name);
        ImageSpec spec = new ImageSpec(engine, base, null, List.of("linux/arm64"), BakeMode.DATA_DIR, new ImageCredentials("test", "test", "shop", null), List.of(),
            List.of());
        WorkingDirectory.write(directory, spec, new GeneratedScripts(schema, null, null));
        String tag = ContentHash.tag(Instant.now(), ContentHash.of(directory, spec));
        String repository = "database-test-image/" + name + "-arm64";

        ImageBuildStrategy strategy = ImageBuildStrategy.select(true, null);
        assertThat(strategy.pushes()).isTrue();
        List<String> output = new ArrayList<>();
        strategy.build(docker, directory, registry + ":5000/" + repository + ":" + tag, spec.platforms(), output::add);

        assertThat(String.join("\n", output)).doesNotContain("Creating the buildx builder");
        assertThat(platforms(repository, tag)).containsExactly("linux/arm64");

        if (!canRunArm64()) {
            return;
        }
        String image = publishedRegistry + "/" + repository + ":" + tag;
        String container = "database-test-image-arm64-" + name + "-" + suffix;
        try {
            succeed("docker", "run", "--detach", "--name", container, "--platform", "linux/arm64", "--label", "purpose=database-test-image-push-test", image);
            Instant deadline = Instant.now().plus(Duration.ofMinutes(5));
            List<String> exec = new ArrayList<>(List.of("docker", "exec", container));
            exec.addAll(count);
            DockerResult result = run(exec.toArray(String[]::new));
            while (result.exitCode() != 0 && Instant.now().isBefore(deadline)) {
                Thread.sleep(1000);
                result = run(exec.toArray(String[]::new));
            }
            assertThat(result.output().strip()).as("the arm64 container answers with the baked rows").endsWith("2");
        } finally {
            run("docker", "rm", "--force", "--volumes", container);
            run("docker", "image", "rm", "--force", image);
        }
    }

    /** The platforms of the pushed tag: those of an index, or the one of a single manifest, read from its config. */
    private List<String> platforms(String repository, String tag) throws IOException, InterruptedException
    {
        HttpResponse<String> response = get("/v2/" + repository + "/manifests/" + tag, "application/vnd.oci.image.index.v1+json, "
            + "application/vnd.docker.distribution.manifest.list.v2+json, application/vnd.oci.image.manifest.v1+json, application/vnd.docker.distribution.manifest.v2+json");
        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        JsonObject manifest = JsonParser.parseString(response.body()).getAsJsonObject();
        List<String> platforms = new ArrayList<>();
        if (manifest.has("manifests")) {
            for (JsonElement entry : manifest.getAsJsonArray("manifests")) {
                JsonObject platform = entry.getAsJsonObject().getAsJsonObject("platform");
                platforms.add(platform.get("os").getAsString() + "/" + platform.get("architecture").getAsString());
            }
            return platforms;
        }
        String config = manifest.getAsJsonObject("config").get("digest").getAsString();
        JsonObject configuration = JsonParser.parseString(get("/v2/" + repository + "/blobs/" + config, "*/*").body()).getAsJsonObject();
        return List.of(configuration.get("os").getAsString() + "/" + configuration.get("architecture").getAsString());
    }

    private HttpResponse<String> get(String path, String accept) throws IOException, InterruptedException
    {
        try (HttpClient client = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL).build()) {
            return client.send(HttpRequest.newBuilder(URI.create("http://" + publishedRegistry + path)).header("Accept", accept).GET().build(),
                HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        }
    }

    /** Whether this host runs arm64 programs: natively, or through an emulator registered with the kernel. */
    private static boolean canRunArm64()
    {
        String architecture = System.getProperty("os.arch");
        return architecture.equals("aarch64") || architecture.equals("arm64") || Files.exists(Path.of("/proc/sys/fs/binfmt_misc/qemu-aarch64"));
    }

    private record DockerResult(int exitCode, String output)
    {
    }

    private static String succeed(String... command) throws IOException, InterruptedException
    {
        DockerResult result = run(command);
        assertThat(result.exitCode()).as(String.join(" ", command) + "\n" + result.output()).isZero();
        return result.output();
    }

    private static DockerResult run(String... command) throws IOException, InterruptedException
    {
        Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        return new DockerResult(process.waitFor(), output);
    }
}
