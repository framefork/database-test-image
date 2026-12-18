package org.framefork.database.test.image.gradle.testing;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/** The {@code docker} program, for what the tests check and clean up. */
final class Docker
{

    private Docker()
    {
    }

    static Result run(String... arguments) throws IOException, InterruptedException
    {
        List<String> command = new ArrayList<>(List.of("docker"));
        command.addAll(List.of(arguments));
        Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        return new Result(process.waitFor(), output);
    }

    /** Removes every image of the repository that a test built. */
    static void removeImages(String repository) throws IOException, InterruptedException
    {
        for (String image : run("image", "ls", "--format", "{{.Repository}}:{{.Tag}}", repository).output().lines().filter(line -> !line.isBlank()).toList()) {
            run("image", "rm", "--force", image);
        }
    }

    record Result(int exitCode, String output)
    {
    }
}
