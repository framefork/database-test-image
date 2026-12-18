package org.framefork.database.test.image.internal.image;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * Builds the image of a working directory into the local image store, for the host platform alone, with {@code docker buildx build --load}.
 *
 * <p>The platform is explicit, so {@code DOCKER_DEFAULT_PLATFORM} cannot change it. Without a provenance attestation, the image is one manifest, which also
 * the classic image store can hold.
 */
public final class LocalImageBuild
{

    /** The lines of the build's output that a failure message repeats, which hold the error of a failed init script. */
    private static final int TAIL_LINES = 40;

    private LocalImageBuild()
    {
    }

    /**
     * @param image the image name with its tag
     * @param output receives every line the build prints
     * @throws ImageException when {@code docker} is missing or the build fails, with the end of its output
     */
    public static void build(Path directory, String image, Consumer<String> output)
    {
        String platform = hostPlatform();
        run(List.of("docker", "buildx", "build", "--progress=plain", "--provenance=false", "--platform", platform, "--load", "--tag", image, directory.toString()),
            output);
    }

    /** The platform of the Docker server, such as {@code linux/amd64}. */
    static String hostPlatform()
    {
        List<String> lines = new ArrayList<>();
        run(List.of("docker", "version", "--format", "{{.Server.Os}}/{{.Server.Arch}}"), lines::add);
        if (lines.size() != 1 || !lines.getFirst().matches("[a-z0-9]+/[a-z0-9]+")) {
            throw new ImageException("Cannot read the platform of the Docker server; docker version printed: " + String.join("\n", lines));
        }
        return lines.getFirst();
    }

    static void run(List<String> command, Consumer<String> output)
    {
        Process process;
        try {
            process = new ProcessBuilder(command).redirectErrorStream(true).start();
        } catch (IOException e) {
            throw new ImageException("Cannot start " + command.getFirst() + ", which builds the image. Install Docker and put docker on the PATH: " + e.getMessage(), e);
        }
        ArrayDeque<String> tail = new ArrayDeque<>();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                output.accept(line);
                tail.addLast(line);
                if (tail.size() > TAIL_LINES) {
                    tail.removeFirst();
                }
            }
            int exit = process.waitFor();
            if (exit != 0) {
                throw new ImageException(String.join(" ", command) + " failed with exit code " + exit + ". The end of its output:\n" + String.join("\n", tail));
            }
        } catch (IOException e) {
            process.destroyForcibly();
            throw new ImageException("Cannot read the output of " + String.join(" ", command) + ": " + e.getMessage(), e);
        } catch (InterruptedException e) {
            process.destroyForcibly();
            Thread.currentThread().interrupt();
            throw new ImageException("The build was interrupted: " + String.join(" ", command), e);
        }
    }
}
