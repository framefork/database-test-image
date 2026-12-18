package org.framefork.database.test.image.gradle.testing;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Predicate;
import java.util.stream.Stream;
import org.gradle.testkit.runner.BuildResult;
import org.gradle.testkit.runner.GradleRunner;
import org.gradle.tooling.CancellationTokenSource;
import org.gradle.tooling.GradleConnectionException;
import org.gradle.tooling.GradleConnector;
import org.gradle.tooling.ProjectConnection;
import org.gradle.tooling.ResultHandler;
import org.jspecify.annotations.Nullable;

/**
 * A consumer build under test: a project directory with a settings file that resolves the plugin from the hermetic TestKit repository by its marker,
 * exactly as a consumer resolves it from Maven Central, and with that repository plus Maven Central for its dependencies.
 */
final class ConsumerBuild
{

    static final String REPOSITORY = Objects.requireNonNull(System.getProperty("testkit.repository"), "testkit.repository");
    static final String PLUGIN_VERSION = Objects.requireNonNull(System.getProperty("testkit.pluginVersion"), "testkit.pluginVersion");
    private static final Path TESTKIT_DIR = Path.of(Objects.requireNonNull(System.getProperty("testkit.dir"), "testkit.dir"));
    private static final Path GRADLE_HOME = Path.of(Objects.requireNonNull(System.getProperty("testkit.gradleHome"), "testkit.gradleHome"));

    static final String[] CONFIGURATION_CACHE = {"--configuration-cache", "--configuration-cache-problems=fail"};

    final Path dir;
    private final Map<String, String> environment = new HashMap<>();
    private @Nullable String gradleVersion;

    /**
     * Every build gets the test's environment, with Google's application default credentials pointing at a file that does not exist and an empty gcloud
     * configuration, so that no build under test can reach a Google service with the credentials of the machine.
     */
    ConsumerBuild(Path dir)
    {
        this.dir = dir;
        environment.putAll(System.getenv());
        environment.put("GOOGLE_APPLICATION_CREDENTIALS", dir.resolve("no-google-credentials.json").toString());
        environment.put("CLOUDSDK_CONFIG", dir.resolve("no-gcloud-config").toString());
    }

    /** The repositories block of the settings' pluginManagement and of every build script. */
    static String repositories()
    {
        return """
                maven { url = uri("%s") }
                mavenCentral()
            """.formatted(Path.of(REPOSITORY).toUri());
    }

    /** The TestKit daemons' memory: every task run loads the module again in an isolated worker class loader. */
    static final String GRADLE_PROPERTIES = "org.gradle.jvmargs=-Xmx1g -XX:MaxMetaspaceSize=1g\n";

    /** A Kotlin settings file that resolves the plugin from the TestKit repository, and the daemon's memory settings. */
    ConsumerBuild settings()
    {
        write("gradle.properties", GRADLE_PROPERTIES);
        return write("settings.gradle.kts", """
            pluginManagement {
                repositories {
            %s        gradlePluginPortal()
                }
            }

            rootProject.name = "consumer"
            """.formatted(repositories()));
    }

    /** A Kotlin build script with the plugin, {@code plugins} before it, and {@code body} after it. */
    ConsumerBuild buildScript(String plugins, String body)
    {
        return write("build.gradle.kts", """
            plugins {
                %s
                id("org.framefork.database-test-image") version "%s"
            }

            repositories {
            %s}

            %s
            """.formatted(plugins, PLUGIN_VERSION, repositories(), body));
    }

    ConsumerBuild write(String relativePath, String content)
    {
        try {
            Path file = dir.resolve(relativePath);
            Files.createDirectories(file.getParent());
            Files.writeString(file, content, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return this;
    }

    String read(String relativePath)
    {
        try {
            return Files.readString(dir.resolve(relativePath), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    boolean exists(String relativePath)
    {
        return Files.exists(dir.resolve(relativePath));
    }

    /**
     * Writes a {@code docker} program into {@code fake-docker/} that records its calls and {@code DOCKER_CONFIG} into {@code docker-calls.txt}, finds no
     * image, and builds one in {@code FAKE_BUILD_SECONDS} seconds. A build writes {@code start <nanoseconds> <process id> <arguments>} and
     * {@code end <nanoseconds>}, or {@code terminated} on a termination signal. Put the directory first on the {@code PATH} to use it.
     */
    Path fakeDocker()
    {
        Path calls = dir.resolve("docker-calls.txt");
        write("fake-docker/docker", """
            #!/bin/sh
            case "$1 $2" in
                "image ls") echo "image ls DOCKER_CONFIG=$DOCKER_CONFIG" >> '%1$s'; exit 0 ;;
                "version --format") echo "linux/amd64"; exit 0 ;;
                "buildx build")
                    echo "start $(date +%%s%%N) $$ $*" >> '%1$s'
                    trap 'echo "terminated" >> '"'"'%1$s'"'"'; exit 143' TERM
                    sleep "${FAKE_BUILD_SECONDS:-0}"
                    echo "end $(date +%%s%%N)" >> '%1$s'
                    exit 0 ;;
            esac
            echo "unexpected call: $*"
            exit 99
            """.formatted(calls));
        try {
            Files.setPosixFilePermissions(dir.resolve("fake-docker/docker"), PosixFilePermissions.fromString("rwxr-xr-x"));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return dir.resolve("fake-docker");
    }

    /** Runs the build with this environment variable on top of the test's own environment. */
    ConsumerBuild environment(String name, String value)
    {
        environment.put(name, value);
        return this;
    }

    /** Runs the builds with this Gradle version instead of the one that runs the test. */
    ConsumerBuild gradleVersion(String version)
    {
        this.gradleVersion = version;
        return this;
    }

    BuildResult build(String... arguments)
    {
        return runner(arguments).build();
    }

    BuildResult buildAndFail(String... arguments)
    {
        return runner(arguments).buildAndFail();
    }

    /**
     * Runs the build as a user does, with the Gradle that runs this test in a process of its own, and without the daemon, so no process is left. Shares the
     * Gradle user home of the TestKit builds, so what they downloaded is not downloaded again.
     */
    ProcessResult buildInProcessOfItsOwn(String... arguments) throws IOException, InterruptedException
    {
        List<String> command = new ArrayList<>(List.of(GRADLE_HOME.resolve("bin/gradle").toString(), "--no-daemon", "--gradle-user-home", TESTKIT_DIR.toString()));
        command.addAll(List.of(arguments));
        Path output = dir.resolve("process-output.txt");
        ProcessBuilder builder = new ProcessBuilder(command).directory(dir.toFile()).redirectErrorStream(true).redirectOutput(output.toFile());
        builder.environment().putAll(environment);
        builder.environment().put("JAVA_HOME", System.getProperty("java.home"));
        Process process = builder.start();
        try {
            if (!process.waitFor(5, TimeUnit.MINUTES)) {
                throw new IllegalStateException("The build did not end:\n" + Files.readString(output));
            }
        } finally {
            process.descendants().forEach(ProcessHandle::destroyForcibly);
            process.destroyForcibly();
        }
        return new ProcessResult(process.exitValue(), Files.readString(output));
    }

    /**
     * Runs the build through the Tooling API, as an IDE does, and cancels it once {@code docker-calls.txt} holds a line that {@code cancelWhen} accepts.
     * Fails when no such line appears within three minutes.
     *
     * @return the failure the build ended with, and its output
     */
    CancelledBuild buildAndCancel(Predicate<String> cancelWhen, String... arguments) throws IOException, InterruptedException, ExecutionException, TimeoutException
    {
        // The Tooling API starts a daemon of its own, which should not stay idle for hours after the test.
        write("gradle.properties", GRADLE_PROPERTIES + "org.gradle.daemon.idletimeout=60000\n");
        Path calls = dir.resolve("docker-calls.txt");
        GradleConnector connector = GradleConnector.newConnector().forProjectDirectory(dir.toFile()).useGradleUserHomeDir(TESTKIT_DIR.toFile());
        if (gradleVersion != null) {
            connector.useGradleVersion(gradleVersion);
        } else {
            connector.useInstallation(GRADLE_HOME.toFile());
        }
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        CancellationTokenSource cancellation = GradleConnector.newCancellationTokenSource();
        CompletableFuture<@Nullable Throwable> end = new CompletableFuture<>();
        try (ProjectConnection connection = connector.connect()) {
            connection.newBuild()
                .withArguments(arguments)
                .setEnvironmentVariables(environment)
                .setStandardOutput(output)
                .setStandardError(output)
                .withCancellationToken(cancellation.token())
                .run(new ResultHandler<Void>()
                {
                    @Override
                    public void onComplete(Void result)
                    {
                        end.complete(null);
                    }

                    @Override
                    public void onFailure(GradleConnectionException failure)
                    {
                        end.complete(failure);
                    }
                });
            long deadline = System.nanoTime() + TimeUnit.MINUTES.toNanos(3);
            while (!end.isDone() && !(Files.exists(calls) && Files.readAllLines(calls).stream().anyMatch(cancelWhen))) {
                if (System.nanoTime() > deadline) {
                    throw new IllegalStateException("The build did not reach the point to cancel at:\n" + output.toString(StandardCharsets.UTF_8));
                }
                Thread.sleep(100);
            }
            if (end.isDone()) {
                throw new IllegalStateException("The build ended before it was cancelled:\n" + output.toString(StandardCharsets.UTF_8));
            }
            cancellation.cancel();
            return new CancelledBuild(end.get(2, TimeUnit.MINUTES), output.toString(StandardCharsets.UTF_8));
        }
    }

    /** What a cancelled build ended with. */
    record CancelledBuild(@Nullable Throwable failure, String output)
    {
    }

    /** What a build in a process of its own ended with. */
    record ProcessResult(int exitCode, String output)
    {
    }

    /** The files under the directory that contain the text. The last character may be missing: the configuration cache sets a bit on a string's last byte. */
    static List<Path> filesWith(Path directory, String text) throws IOException
    {
        String searched = text.substring(0, text.length() - 1);
        try (Stream<Path> files = Files.walk(directory)) {
            List<Path> found = new ArrayList<>();
            for (Path file : files.filter(Files::isRegularFile).toList()) {
                if (Files.readString(file, StandardCharsets.ISO_8859_1).contains(searched)) {
                    found.add(file);
                }
            }
            return found;
        }
    }

    private GradleRunner runner(String... arguments)
    {
        List<String> all = new ArrayList<>(List.of(arguments));
        all.add("--stacktrace");
        GradleRunner runner = GradleRunner.create()
            .withProjectDir(dir.toFile())
            .withTestKitDir(TESTKIT_DIR.toFile())
            .withArguments(all)
            .forwardOutput();
        runner.withEnvironment(environment);
        if (gradleVersion != null) {
            runner.withGradleVersion(gradleVersion);
        }
        return runner;
    }
}
