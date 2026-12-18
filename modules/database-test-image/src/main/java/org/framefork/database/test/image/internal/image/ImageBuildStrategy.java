package org.framefork.database.test.image.internal.image;

import java.nio.file.Path;
import java.util.List;
import java.util.function.Consumer;
import org.jspecify.annotations.Nullable;

/**
 * How the image of a working directory is built, and where it goes. {@link #select} is the one place that picks a strategy, so another way to build, such
 * as a remote builder, is one more implementation and one more case there.
 */
public interface ImageBuildStrategy
{

    /** Whether the image goes to its registry, where a reused tag is looked up; otherwise it goes to the local image store. */
    boolean pushes();

    /**
     * Builds the image.
     *
     * @param image the image name with its tag
     * @param platforms the configured platforms; a strategy that builds for the host alone ignores them
     * @param output receives every line the commands print
     * @throws ImageException when {@code docker} is missing or the build fails, with the end of its output
     */
    void build(DockerCli docker, Path directory, String image, List<String> platforms, Consumer<String> output);

    /**
     * @param push whether the image is pushed
     * @param pushBuilder the buildx builder of a push, used as it is, or null for the library's own {@code docker-container} builder
     */
    static ImageBuildStrategy select(boolean push, @Nullable String pushBuilder)
    {
        return push ? new PushImageBuild(pushBuilder) : new LocalImageBuild();
    }
}
