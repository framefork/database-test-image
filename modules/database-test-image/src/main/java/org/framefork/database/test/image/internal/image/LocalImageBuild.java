package org.framefork.database.test.image.internal.image;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * Builds the image of a working directory into the local image store, for the host platform alone, with {@code docker buildx build --load} on the selected
 * builder.
 *
 * <p>The platform is explicit, so {@code DOCKER_DEFAULT_PLATFORM} cannot change it. Without a provenance attestation, the image is one manifest, which also
 * the classic image store can hold.
 */
public record LocalImageBuild() implements ImageBuildStrategy
{

    @Override
    public boolean pushes()
    {
        return false;
    }

    /** Builds for the platform of the Docker server; the configured platforms are those of a pushed image. */
    @Override
    public void build(DockerCli docker, Path directory, String image, List<String> platforms, Consumer<String> output)
    {
        build(docker, directory, image, output);
    }

    /**
     * Builds with {@code docker} on this process's {@code PATH}.
     *
     * @see #build(DockerCli, Path, String, Consumer)
     */
    public static void build(Path directory, String image, Consumer<String> output)
    {
        build(DockerCli.fromProcess(), directory, image, output);
    }

    /**
     * @param image the image name with its tag
     * @param output receives every line the build prints
     * @throws ImageException when {@code docker} is missing or the build fails, with the end of its output
     */
    public static void build(DockerCli docker, Path directory, String image, Consumer<String> output)
    {
        String platform = hostPlatform(docker);
        docker.run(List.of("buildx", "build", "--progress=plain", "--provenance=false", "--platform", platform, "--load", "--tag", image, directory.toString()), output);
    }

    /** The platform of the Docker server, such as {@code linux/amd64}. */
    static String hostPlatform(DockerCli docker)
    {
        List<String> lines = new ArrayList<>();
        docker.run(List.of("version", "--format", "{{.Server.Os}}/{{.Server.Arch}}"), lines::add);
        if (lines.size() != 1 || !lines.getFirst().matches("[a-z0-9]+/[a-z0-9]+")) {
            throw new ImageException("Cannot read the platform of the Docker server; docker version printed: " + String.join("\n", lines));
        }
        return lines.getFirst();
    }
}
