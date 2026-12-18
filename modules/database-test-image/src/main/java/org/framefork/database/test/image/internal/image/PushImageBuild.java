package org.framefork.database.test.image.internal.image;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import org.jspecify.annotations.Nullable;

/**
 * Builds the image of a working directory for every configured platform and pushes it, with {@code docker buildx build --push}.
 *
 * <p>The build runs on a builder of its own, {@value #BUILDER}, with the {@code docker-container} driver, created when it is missing. That driver bakes a
 * foreign platform with the emulators that BuildKit bundles, so the host needs no registered QEMU; the {@code docker} driver fails there with
 * {@code exec format error}. Nothing here registers emulators, as that takes a privileged container: when a build still fails with
 * {@code exec format error}, the message names the command that registers them.
 *
 * <p>Without a provenance attestation, a pushed image has exactly one manifest per platform.
 *
 * @param builder the builder to use as it is, or null for {@value #BUILDER}, which is created when it is missing
 */
public record PushImageBuild(@Nullable String builder) implements ImageBuildStrategy
{

    /** The name of the builder that this library creates and reuses. */
    public static final String BUILDER = "framefork-database-test-image";

    static final String EMULATOR_HINT = "A build step ran for a platform that this machine cannot run. Register the QEMU emulators once, then build again:\n"
        + "docker run --privileged --rm tonistiigi/binfmt --install all";

    /** The hint when a build on {@value #BUILDER} fails, as a broken builder container fails every build until it is removed. */
    static final String BUILDER_HINT = "When the builder itself is broken, remove it, and the next build creates it again: docker buildx rm " + BUILDER;

    @Override
    public boolean pushes()
    {
        return true;
    }

    @Override
    public void build(DockerCli docker, Path directory, String image, List<String> platforms, Consumer<String> output)
    {
        build(docker, directory, image, platforms, builder, output);
    }

    /**
     * @param image the image name with its tag
     * @param platforms the platforms of the image, such as {@code linux/amd64}
     * @param builderName the builder to use as it is, or null for {@value #BUILDER}, which is created when it is missing
     * @param output receives every line the commands print
     * @throws ImageException when {@code docker} is missing, the builder cannot be created, or the build fails, with the end of its output
     */
    public static void build(DockerCli docker, Path directory, String image, List<String> platforms, @Nullable String builderName, Consumer<String> output)
    {
        if (platforms.isEmpty()) {
            throw new IllegalArgumentException("A pushed image needs at least one platform");
        }
        String name = builderName;
        if (name == null) {
            ensureBuilder(docker, output);
            name = BUILDER;
        }
        AtomicBoolean execFormatError = new AtomicBoolean();
        try {
            docker.run(List.of("buildx", "build", "--progress=plain", "--provenance=false", "--builder", name, "--platform", String.join(",", platforms), "--push",
                "--tag", image, directory.toString()), line -> {
                    if (line.contains("exec format error")) {
                        execFormatError.set(true);
                    }
                    output.accept(line);
                });
        } catch (ImageException e) {
            if (execFormatError.get()) {
                throw new ImageException(e.getMessage() + "\n" + EMULATOR_HINT, e);
            }
            if (builderName == null) {
                throw new ImageException(e.getMessage() + "\n" + BUILDER_HINT, e);
            }
            throw e;
        }
    }

    /** Creates {@value #BUILDER} unless {@code docker buildx inspect} finds it. */
    static void ensureBuilder(DockerCli docker, Consumer<String> output)
    {
        if (docker.query(List.of("buildx", "inspect", BUILDER)).exitCode() == 0) {
            return;
        }
        output.accept("Creating the buildx builder " + BUILDER + " with the docker-container driver");
        docker.run(List.of("buildx", "create", "--name", BUILDER, "--driver", "docker-container", "--bootstrap"), output);
    }
}
