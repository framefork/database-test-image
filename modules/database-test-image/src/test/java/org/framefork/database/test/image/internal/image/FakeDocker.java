package org.framefork.database.test.image.internal.image;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * A {@code docker} program that records its calls and answers as the test tells it, through environment variables: {@code FAKE_INSPECT_EXIT} for
 * {@code buildx inspect}, {@code FAKE_BUILD_OUTPUT} and {@code FAKE_BUILD_EXIT} for {@code buildx build}, {@code FAKE_LS_OUTPUT} and {@code FAKE_LS_EXIT}
 * for {@code image ls}.
 */
final class FakeDocker
{

    private final Path calls;

    private final Map<String, String> environment = new HashMap<>();

    private final Path executable;

    FakeDocker(Path directory) throws IOException
    {
        this.calls = directory.resolve("docker-calls.txt");
        this.executable = directory.resolve("docker");
        Files.writeString(executable, """
            #!/bin/sh
            echo "$*" >> '%s'
            case "$1 $2" in
                "buildx inspect") exit "${FAKE_INSPECT_EXIT:-0}" ;;
                "buildx create") echo "created $4"; exit 0 ;;
                "buildx build") printf '%%s\\n' "${FAKE_BUILD_OUTPUT:-}"; exit "${FAKE_BUILD_EXIT:-0}" ;;
                "image ls") printf '%%s' "${FAKE_LS_OUTPUT:-}"; exit "${FAKE_LS_EXIT:-0}" ;;
                "version --format") echo "linux/amd64"; exit 0 ;;
            esac
            echo "unexpected call: $*"
            exit 99
            """.formatted(calls), StandardCharsets.UTF_8);
        Files.setPosixFilePermissions(executable, PosixFilePermissions.fromString("rwxr-xr-x"));
        environment.put("PATH", "/usr/bin:/bin");
    }

    FakeDocker with(String name, String value)
    {
        environment.put(name, value);
        return this;
    }

    DockerCli cli()
    {
        return new DockerCli(executable.toString(), environment);
    }

    List<String> calls() throws IOException
    {
        return Files.exists(calls) ? Files.readAllLines(calls) : List.of();
    }
}
