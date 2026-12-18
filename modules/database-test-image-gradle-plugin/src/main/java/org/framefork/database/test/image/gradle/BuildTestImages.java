package org.framefork.database.test.image.gradle;

import org.gradle.api.DefaultTask;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.options.Option;
import org.gradle.work.DisableCachingByDefault;

/** Builds every image of the project; {@code --no-push} reaches each image task that the command line does not set otherwise. */
@DisableCachingByDefault(because = "Only depends on the image tasks")
public abstract class BuildTestImages extends DefaultTask
{

    public BuildTestImages()
    {
        getPush().convention(true);
    }

    @Input
    @Option(option = "push", description = "Pushes every image for every platform. --no-push builds for the platform of the Docker server and loads the images into the local Docker.")
    public abstract Property<Boolean> getPush();
}
