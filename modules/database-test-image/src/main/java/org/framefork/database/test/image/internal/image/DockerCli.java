package org.framefork.database.test.image.internal.image;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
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

    /** How long a stopped program may take to end after its termination signal before it is killed. */
    static final Duration STOP_GRACE = Duration.ofSeconds(10);

    public DockerCli
    {
        environment = environment == null ? null : Map.copyOf(environment);
    }

    /** {@code docker} on this process's {@code PATH}, with this process's environment. */
    public static DockerCli fromProcess()
    {
        return new DockerCli("docker", null);
    }

    /**
     * The program to start. {@link ProcessBuilder} looks a bare name up on the {@code PATH} of this process, never on the one of the environment it gets, so
     * a bare name is looked up here on the environment's {@code PATH}. A Gradle daemon keeps the {@code PATH} of the shell that started it.
     */
    String program()
    {
        if (environment == null || executable.contains(File.separator)) {
            return executable;
        }
        String path = environment.get("PATH");
        if (path == null) {
            return executable;
        }
        for (String directory : path.split(File.pathSeparator)) {
            if (directory.isEmpty()) {
                continue;
            }
            try {
                Path candidate = Path.of(directory, executable);
                if (Files.isRegularFile(candidate) && Files.isExecutable(candidate)) {
                    return candidate.toString();
                }
            } catch (InvalidPathException e) {
                // Not a directory that can hold the program.
            }
        }
        return executable;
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

    /**
     * Runs the program and passes its output to {@code output} on the calling thread. A separate thread reads the output, so the calling thread waits in an
     * interruptible call: when it is interrupted, as a build tool does on a cancel, the program gets a termination signal, which makes {@code docker buildx}
     * cancel the build, and is killed when it has not ended after {@link #STOP_GRACE}. The program is stopped the same way when {@code output} throws.
     */
    private int execute(List<String> arguments, Consumer<String> output)
    {
        List<String> command = new ArrayList<>();
        command.add(program());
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
        BlockingQueue<Output> lines = new LinkedBlockingQueue<>();
        Thread reader = Thread.ofPlatform().daemon().name("docker-output-" + process.pid()).start(() -> read(process, lines));
        try {
            process.getOutputStream().close();
            while (true) {
                Output next = lines.take();
                if (next instanceof Output.Line line) {
                    output.accept(line.text());
                } else if (next instanceof Output.End end) {
                    IOException failure = end.failure();
                    if (failure != null) {
                        stop(process);
                        throw new ImageException("Cannot read the output of " + describe(arguments) + ": " + failure.getMessage(), failure);
                    }
                    break;
                }
            }
            return process.waitFor();
        } catch (IOException e) {
            stop(process);
            throw new ImageException("Cannot close the input of " + describe(arguments) + ": " + e.getMessage(), e);
        } catch (InterruptedException e) {
            stop(process);
            reader.interrupt();
            Thread.currentThread().interrupt();
            throw new ImageException("Interrupted while running " + describe(arguments) + "; the docker process was stopped", e);
        } catch (RuntimeException | Error e) {
            // From the output consumer: nobody reads the rest of the output, so the program must not go on.
            stop(process);
            throw e;
        }
    }

    private static void read(Process process, BlockingQueue<Output> lines)
    {
        IOException failure = null;
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                lines.add(new Output.Line(line));
            }
        } catch (IOException e) {
            failure = e;
        }
        lines.add(new Output.End(failure));
    }

    /**
     * Asks the program and its children to end, then kills them when they have not ended in time. Waits without reacting to interrupts. The children get the
     * signal too, because {@code docker buildx} runs the buildx plugin as a child process.
     */
    private static void stop(Process process)
    {
        process.descendants().forEach(ProcessHandle::destroy);
        process.destroy();
        boolean interrupted = false;
        long deadline = System.nanoTime() + STOP_GRACE.toNanos();
        while (process.isAlive()) {
            long left = deadline - System.nanoTime();
            if (left <= 0) {
                process.descendants().forEach(ProcessHandle::destroyForcibly);
                process.destroyForcibly();
                break;
            }
            try {
                process.waitFor(left, TimeUnit.NANOSECONDS);
            } catch (InterruptedException e) {
                interrupted = true;
            }
        }
        if (interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    /** What the reading thread hands over: a line, or the end of the output with the error that ended it early. */
    private sealed interface Output
    {

        record Line(String text) implements Output
        {
        }

        record End(@Nullable IOException failure) implements Output
        {
        }
    }

    String describe(List<String> arguments)
    {
        return "docker " + String.join(" ", arguments);
    }
}
