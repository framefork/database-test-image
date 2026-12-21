package org.framefork.database.test.image.gradle.internal;

import java.util.List;
import org.framefork.database.test.image.manifest.DatabaseTestImageManifest;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.InputFiles;
import org.gradle.api.tasks.Optional;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.process.CommandLineArgumentProvider;

/**
 * The system property {@code database-test-image.manifest.<image>} of a test task: the absolute path of the image's manifest, so that
 * {@link DatabaseTestImageManifest#locate(String, String)} finds it whatever the working directory of the tests is.
 *
 * <p>The path is resolved when the task runs, not while the build is configured. The manifest is an input of the task by its relative path, so a new build
 * of the image runs the tests again; the absolute path in the argument is no input, so the task stays relocatable for the build cache. A missing manifest is
 * an input too; the property then names the path where the first build writes it, and the test that reads it says so.
 */
public abstract class ManifestSystemProperty implements CommandLineArgumentProvider
{

    @Input
    public abstract Property<String> getImageName();

    @InputFiles
    @PathSensitive(PathSensitivity.RELATIVE)
    @Optional
    public abstract RegularFileProperty getManifest();

    @Override
    public Iterable<String> asArguments()
    {
        if (!getManifest().isPresent()) {
            return List.of();
        }
        return List.of("-D" + DatabaseTestImageManifest.SYSTEM_PROPERTY_PREFIX + getImageName().get() + "=" + getManifest().get().getAsFile().getAbsolutePath());
    }
}
