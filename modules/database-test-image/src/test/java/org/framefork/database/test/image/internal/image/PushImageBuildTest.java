package org.framefork.database.test.image.internal.image;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PushImageBuildTest
{

    @TempDir
    Path temp;

    @Test
    void theLibrarysBuilderIsCreatedWhenMissingAndBuildsEveryPlatformWithoutAttestations() throws IOException
    {
        FakeDocker docker = new FakeDocker(temp).with("FAKE_INSPECT_EXIT", "1");
        List<String> output = new ArrayList<>();

        PushImageBuild.build(docker.cli(), temp.resolve("image"), "registry.example.com/shop:202612181200-0123456789ab", List.of("linux/amd64", "linux/arm64"), null,
            output::add);

        assertThat(docker.calls()).containsExactly(
            "buildx inspect framefork-database-test-image",
            "buildx create --name framefork-database-test-image --driver docker-container --bootstrap",
            "buildx build --progress=plain --provenance=false --builder framefork-database-test-image --platform linux/amd64,linux/arm64 --push"
                + " --tag registry.example.com/shop:202612181200-0123456789ab " + temp.resolve("image"));
        assertThat(output).contains("Creating the buildx builder framefork-database-test-image with the docker-container driver", "created framefork-database-test-image");
    }

    @Test
    void anExistingBuilderIsReused() throws IOException
    {
        FakeDocker docker = new FakeDocker(temp);

        PushImageBuild.build(docker.cli(), temp, "shop:t", List.of("linux/amd64"), null, line -> {
        });

        assertThat(docker.calls()).hasSize(2).first().isEqualTo("buildx inspect framefork-database-test-image");
    }

    @Test
    void aGivenBuilderIsUsedAsItIs() throws IOException
    {
        FakeDocker docker = new FakeDocker(temp);

        PushImageBuild.build(docker.cli(), temp, "shop:t", List.of("linux/amd64"), "default", line -> {
        });

        assertThat(docker.calls()).singleElement().asString().contains("--builder default");
    }

    @Test
    void anExecFormatErrorNamesTheCommandThatRegistersTheEmulators() throws IOException
    {
        FakeDocker docker = new FakeDocker(temp).with("FAKE_BUILD_OUTPUT", "#9 0.112 exec /bin/sh: exec format error").with("FAKE_BUILD_EXIT", "1");

        assertThatThrownBy(() -> PushImageBuild.build(docker.cli(), temp, "shop:t", List.of("linux/arm64"), "default", line -> {
        }))
            .isInstanceOf(ImageException.class)
            .hasMessageContaining("failed with exit code 1. The end of its output:\n#9 0.112 exec /bin/sh: exec format error\n")
            .hasMessageEndingWith("docker run --privileged --rm tonistiigi/binfmt --install all");
    }

    @Test
    void aFailingBuildShowsTheCommandTheExitCodeAndTheOutput() throws IOException
    {
        FakeDocker docker = new FakeDocker(temp).with("FAKE_BUILD_OUTPUT", "ERROR: failed to push: unauthorized").with("FAKE_BUILD_EXIT", "1");

        assertThatThrownBy(() -> PushImageBuild.build(docker.cli(), temp, "shop:t", List.of("linux/amd64"), "default", line -> {
        }))
            .hasMessageStartingWith("docker buildx build --progress=plain --provenance=false --builder default --platform linux/amd64 --push --tag shop:t ")
            .hasMessageEndingWith("failed with exit code 1. The end of its output:\nERROR: failed to push: unauthorized")
            .hasMessageNotContaining("binfmt");
    }

    @Test
    void aMissingDockerProgramSaysToInstallDocker()
    {
        DockerCli missing = new DockerCli(temp.resolve("no-such-docker").toString(), Map.of());

        assertThatThrownBy(() -> PushImageBuild.build(missing, temp, "shop:t", List.of("linux/amd64"), null, line -> {
        }))
            .isInstanceOf(ImageException.class)
            .hasMessageStartingWith("Cannot start " + temp.resolve("no-such-docker") + ", which builds the image. Install Docker and put docker on the PATH: ");
    }
}
