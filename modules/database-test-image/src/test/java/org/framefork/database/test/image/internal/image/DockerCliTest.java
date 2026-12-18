package org.framefork.database.test.image.internal.image;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** A cancel, which a build tool sends as an interrupt, stops a {@code docker} program that prints nothing and never ends on its own. */
class DockerCliTest
{

    @TempDir
    Path temp;

    @Test
    void anInterruptStopsTheProgramAndItsChildren() throws Exception
    {
        Path pids = temp.resolve("pids");
        Path executable = temp.resolve("docker");
        Files.writeString(executable, """
            #!/bin/sh
            sleep 600 &
            echo "$$ $!" > '%s'
            echo started
            wait
            """.formatted(pids), StandardCharsets.UTF_8);
        Files.setPosixFilePermissions(executable, PosixFilePermissions.fromString("rwxr-xr-x"));
        DockerCli docker = new DockerCli(executable.toString(), Map.of("PATH", "/usr/bin:/bin"));

        List<String> output = new CopyOnWriteArrayList<>();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        AtomicReference<Boolean> interruptedAfter = new AtomicReference<>();
        Thread runner = Thread.ofPlatform().start(() -> {
            try {
                docker.run(List.of("buildx", "build"), output::add);
            } catch (RuntimeException e) {
                failure.set(e);
            }
            interruptedAfter.set(Thread.currentThread().isInterrupted());
        });

        Instant deadline = Instant.now().plus(Duration.ofSeconds(20));
        while (!output.contains("started") && Instant.now().isBefore(deadline)) {
            Thread.sleep(20);
        }
        assertThat(output).as("the output arrives while the program runs").containsExactly("started");
        List<ProcessHandle> processes = List.of(Files.readString(pids).strip().split(" ")).stream()
            .map(pid -> ProcessHandle.of(Long.parseLong(pid)))
            .flatMap(Optional::stream)
            .toList();
        assertThat(processes).hasSize(2);

        Instant cancelled = Instant.now();
        runner.interrupt();
        runner.join(Duration.ofSeconds(30));

        assertThat(runner.isAlive()).isFalse();
        assertThat(Duration.between(cancelled, Instant.now())).isLessThan(Duration.ofSeconds(15));
        assertThat(failure.get()).isInstanceOf(ImageException.class).hasMessage("Interrupted while running docker buildx build; the docker process was stopped");
        assertThat(interruptedAfter.get()).isTrue();
        for (ProcessHandle process : processes) {
            process.onExit().get();
            assertThat(process.isAlive()).isFalse();
        }
    }

    @Test
    void aFailingOutputConsumerStopsTheProgramAndItsChildren() throws Exception
    {
        Path pids = temp.resolve("pids");
        Path executable = temp.resolve("docker");
        Files.writeString(executable, """
            #!/bin/sh
            sleep 600 &
            echo "$$ $!" > '%s'
            echo started
            wait
            """.formatted(pids), StandardCharsets.UTF_8);
        Files.setPosixFilePermissions(executable, PosixFilePermissions.fromString("rwxr-xr-x"));
        DockerCli docker = new DockerCli(executable.toString(), Map.of("PATH", "/usr/bin:/bin"));

        Instant started = Instant.now();
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> docker.run(List.of("buildx", "build"), line -> {
            throw new IllegalStateException("the log is closed");
        })).isInstanceOf(IllegalStateException.class).hasMessage("the log is closed");

        assertThat(Duration.between(started, Instant.now())).isLessThan(Duration.ofSeconds(15));
        for (String pid : Files.readString(pids).strip().split(" ")) {
            Optional<ProcessHandle> process = ProcessHandle.of(Long.parseLong(pid));
            if (process.isPresent()) {
                process.get().onExit().get(20, TimeUnit.SECONDS);
                assertThat(process.get().isAlive()).isFalse();
            }
        }
    }

    @Test
    void aFailingProgramReportsTheEndOfItsOutput() throws IOException
    {
        Path executable = temp.resolve("docker");
        Files.writeString(executable, "#!/bin/sh\necho one\necho two >&2\nexit 3\n", StandardCharsets.UTF_8);
        Files.setPosixFilePermissions(executable, PosixFilePermissions.fromString("rwxr-xr-x"));
        DockerCli docker = new DockerCli(executable.toString(), Map.of("PATH", "/usr/bin:/bin"));

        List<String> output = new CopyOnWriteArrayList<>();
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> docker.run(List.of("version"), output::add))
            .isInstanceOf(ImageException.class)
            .hasMessage("docker version failed with exit code 3. The end of its output:\none\ntwo");
        assertThat(output).containsExactly("one", "two");
    }

    @Test
    void aBareNameIsLookedUpOnThePathOfTheEnvironmentNotOfThisProcess() throws IOException
    {
        Path directory = Files.createDirectories(temp.resolve("bin"));
        Path executable = directory.resolve("docker-of-the-environment");
        Files.writeString(executable, "#!/bin/sh\necho \"from the environment: $*\"\n", StandardCharsets.UTF_8);
        Files.setPosixFilePermissions(executable, PosixFilePermissions.fromString("rwxr-xr-x"));
        DockerCli docker = new DockerCli("docker-of-the-environment", Map.of("PATH", temp.resolve("missing") + ":" + directory + ":/usr/bin:/bin"));

        assertThat(docker.program()).isEqualTo(executable.toString());
        assertThat(docker.query(List.of("version")).lines()).containsExactly("from the environment: version");
        assertThat(new DockerCli("docker-of-the-environment", null).program()).isEqualTo("docker-of-the-environment");
        assertThat(new DockerCli("docker-of-the-environment", Map.of("PATH", "/usr/bin:/bin")).program()).isEqualTo("docker-of-the-environment");
    }
}
