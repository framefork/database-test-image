package org.framefork.database.test.image.gradle.testing;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import org.gradle.testkit.runner.BuildResult;
import org.gradle.testkit.runner.TaskOutcome;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The plugin on the lowest Gradle version it supports: the DSL, the worker and the configuration cache. The other tests run on the Gradle of the build. */
class LowestGradleVersionTest
{

    static final String LOWEST_GRADLE_VERSION = "9.0.0";

    @TempDir
    Path dir;

    @Test
    void validateRunsInTheWorker()
    {
        ConsumerBuild build = PluginConfigurationTest.files(new ConsumerBuild(dir).settings().buildScript("", PluginConfigurationTest.KOTLIN_DSL))
            .gradleVersion(LOWEST_GRADLE_VERSION);

        BuildResult result = build.buildAndFail("validateShopTestImage", ConsumerBuild.CONFIGURATION_CACHE[0], ConsumerBuild.CONFIGURATION_CACHE[1]);

        assertThat(result.task(":validateShopTestImage").getOutcome()).isEqualTo(TaskOutcome.FAILED);
        assertThat(result.getOutput()).contains("> The image shop is not valid:", PluginConfigurationTest.NO_WORKING_DIRECTORY);
    }

    /** The reader finds the Gson that the plugin brings onto the build script class path, and no JSON library of Gradle's own. */
    @Test
    void theManifestIsReadWithThePluginsGson()
    {
        ConsumerBuild build = PluginConfigurationTest.files(new ConsumerBuild(dir).settings()
                .buildScript("", PluginConfigurationTest.KOTLIN_DSL + PluginConfigurationTest.PRINT_MANIFEST_KOTLIN))
            .write(PluginConfigurationTest.MANIFEST_FILE, PluginConfigurationTest.MANIFEST)
            .gradleVersion(LOWEST_GRADLE_VERSION);

        assertThat(build.build("printManifest", "--info", ConsumerBuild.CONFIGURATION_CACHE[0], ConsumerBuild.CONFIGURATION_CACHE[1]).getOutput())
            .contains(PluginConfigurationTest.PRINTED_MANIFEST, PluginConfigurationTest.READ_WITH_GSON);
    }
}
