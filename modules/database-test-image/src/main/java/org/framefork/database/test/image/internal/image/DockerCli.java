package org.framefork.database.test.image.internal.image;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import org.jspecify.annotations.Nullable;

/**
 * Runs the {@code docker} program.
 *
 * <p>Docker reads its registry credentials, its builders and its server address from the environment ({@code DOCKER_CONFIG}, {@code DOCKER_HOST}), so the
 * environment is part of the instance: a Gradle daemon that outlives a shell would otherwise run {@code docker} with the environment it started with.
 *
 * @param executable the program, {@code docker} looked up on the {@code PATH} of the environment, or a path
 * @param environment the whole environment of the program, or null for this process's own
 */
public record DockerCli(String executable, @Nullable Map<String, String> environment)
{

    /** The lines of output that a failure message repeats, which hold the error of a failed init script. */
    static final int TAIL_LINES = 40;

    public DockerCli
    {
        environment = environment == null ? null : Map.copyOf(environment);
    }

    /** {@code docker} on this process's {@code PATH}, with this process's environment. */
    public static DockerCli fromProcess()
    {
        return new DockerCli("docker", null);
    }

    /** The output of a finished command. */
    record Result(int exitCode, List<String> lines)
    {
    }

    /**
     * Runs a command and fails when it exits with another code than 0.
     *
     * @param arguments the arguments after {@code docker}
     * @param output receives every line that the command prints, standard error included
     * @throws ImageException when the program cannot start, or the command fails, with the end of its output
     */
    void run(List<String> arguments, Consumer<String> output)
    {
        ArrayDeque<String> tail = new ArrayDeque<>();
        int exit = execute(arguments, line -> {
            output.accept(line);
            tail.addLast(line);
            if (tail.size() > TAIL_LINES) {
                tail.removeFirst();
            }
        });
        if (exit != 0) {
            throw new ImageException(describe(arguments) + " failed with exit code " + exit + ". The end of its output:\n" + String.join("\n", tail));
        }
    }

    /**
     * Runs a command whose failure the caller reads, such as an inspection of something that may not exist.
     *
     * @throws ImageException when the program cannot start
     */
    Result query(List<String> arguments)
    {
        List<String> lines = new ArrayList<>();
        int exit = execute(arguments, lines::add);
        return new Result(exit, List.copyOf(lines));
    }

    private int execute(List<String> arguments, Consumer<String> output)
    {
        List<String> command = new ArrayList<>();
        command.add(executable);
        command.addAll(arguments);
        ProcessBuilder builder = new ProcessBuilder(command).redirectErrorStream(true);
        if (environment != null) {
            builder.environment().clear();
            builder.environment().putAll(environment);
        }
        Process process;
        try {
            process = builder.start();
        } catch (IOException e) {
            throw new ImageException("Cannot start " + executable + ", which builds the image. Install Docker and put docker on the PATH: " + e.getMessage(), e);
        }
        try {
            process.getOutputStream().close();
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    output.accept(line);
                }
            }
            return process.waitFor();
        } catch (IOException e) {
            process.destroyForcibly();
            throw new ImageException("Cannot read the output of " + describe(arguments) + ": " + e.getMessage(), e);
        } catch (InterruptedException e) {
            process.destroyForcibly();
            Thread.currentThread().interrupt();
            throw new ImageException("Interrupted while running " + describe(arguments), e);
        }
    }

    String describe(List<String> arguments)
    {
        return "docker " + String.join(" ", arguments);
    }
}
