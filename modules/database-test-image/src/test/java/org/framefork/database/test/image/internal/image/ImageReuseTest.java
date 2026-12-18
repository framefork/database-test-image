package org.framefork.database.test.image.internal.image;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.framefork.database.test.image.internal.registry.ImageRepository;
import org.framefork.database.test.image.internal.schema.BuildLog;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ImageReuseTest
{

    private static final String HASH = "0123456789ab";

    @TempDir
    Path temp;

    @Test
    void theEarliestTagWithTheHashWinsAndABareHashDoesNotCount()
    {
        assertThat(ImageReuse.earliestTag(List.of("202612181200-" + HASH, "202601010000-" + HASH, HASH, "latest", "202501010000-fedcba987654"), HASH))
            .contains("202601010000-" + HASH);
        assertThat(ImageReuse.earliestTag(List.of(HASH, "x-" + HASH, "2026010100-" + HASH, "202601010000-" + HASH + "-arm64"), HASH)).isEmpty();
    }

    @Test
    void aLocalBuildLooksInTheLocalImageStore() throws IOException
    {
        FakeDocker docker = new FakeDocker(temp).with("FAKE_LS_OUTPUT", "202612181200-" + HASH + "\n<none>\n202601010000-" + HASH + "\n");
        Log log = new Log();

        Optional<String> tag = ImageReuse.existingTag(false, ImageRepository.parse("registry.example.com/team/shop"), HASH, docker.cli(), log);

        assertThat(tag).contains("202601010000-" + HASH);
        assertThat(docker.calls()).containsExactly("image ls --format {{.Tag}} registry.example.com/team/shop");
        assertThat(log.lines).containsExactly("info: The content " + HASH + " already exists as registry.example.com/team/shop:202601010000-" + HASH + "; nothing is built");
    }

    @Test
    void tagsThatCannotBeListedMakeTheBuildBuild() throws IOException
    {
        FakeDocker docker = new FakeDocker(temp).with("FAKE_LS_OUTPUT", "Cannot connect to the Docker daemon").with("FAKE_LS_EXIT", "1");
        Log log = new Log();

        assertThat(ImageReuse.existingTag(false, ImageRepository.parse("shop"), HASH, docker.cli(), log)).isEmpty();
        assertThat(log.lines).containsExactly("warn: Cannot list the tags of shop, so the image is built: docker image ls --format {{.Tag}} shop failed with exit code 1:"
            + " Cannot connect to the Docker daemon");

        Log registryLog = new Log();
        assertThat(ImageReuse.existingTag(true, ImageRepository.parse("127.0.0.1:1/team/shop"), HASH, docker.cli(), registryLog)).isEmpty();
        assertThat(registryLog.lines).singleElement().asString().startsWith("warn: Cannot list the tags of 127.0.0.1:1/team/shop, so the image is built: Cannot reach");
    }

    private static final class Log implements BuildLog
    {

        private final List<String> lines = new ArrayList<>();

        @Override
        public void info(String message)
        {
            lines.add("info: " + message);
        }

        @Override
        public void warn(String message)
        {
            lines.add("warn: " + message);
        }
    }
}
