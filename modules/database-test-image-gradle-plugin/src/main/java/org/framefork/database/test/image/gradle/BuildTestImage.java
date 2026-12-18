package org.framefork.database.test.image.gradle;

import org.framefork.database.test.image.gradle.internal.TestImageLock;
import org.framefork.database.test.image.gradle.internal.TestImageWorkAction;
import org.gradle.api.file.ConfigurableFileCollection;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.provider.MapProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.Internal;
import org.gradle.api.tasks.OutputDirectory;
import org.gradle.api.tasks.OutputFiles;
import org.gradle.api.tasks.TaskAction;
import org.gradle.api.tasks.UntrackedTask;
import org.gradle.api.tasks.options.Option;

/**
 * Builds an image from production, or reuses an image with the same content, then writes its tag into the references and moves the migrations that the
 * archive rules select. {@code --no-push} builds for the platform of the Docker server and loads the image into the local Docker.
 */
@UntrackedTask(because = "Reads production, the registry and the local Docker, which are no task inputs; the content hash of the image decides about reuse")
public abstract class BuildTestImage extends AbstractTestImageTask
{

    /** Whether to push the image for every platform; on by default, or as {@code buildTestImages} says. */
    @Input
    @Option(option = "push", description = "Pushes the image for every platform. --no-push builds for the platform of the Docker server and loads the image into the local Docker.")
    public abstract Property<Boolean> getPush();

    /** The password of each connection that has one, read when the task runs. */
    @Internal
    public abstract MapProperty<String, String> getPasswords();

    /** The environment of the {@code docker} program: the one of the Gradle invocation, not of the daemon that runs it. */
    @Internal
    public abstract MapProperty<String, String> getDockerEnvironment();

    /** Serializes the builds and archive runs of the whole Gradle build. */
    @Internal
    public abstract Property<TestImageLock> getLock();

    @OutputDirectory
    public abstract DirectoryProperty getWorkingDirectory();

    @OutputFiles
    public abstract ConfigurableFileCollection getReferenceFiles();

    @TaskAction
    public void build()
    {
        submit(TestImageWorkAction.BUILD, work -> {
            work.getPush().set(getPush());
            work.getPasswords().set(getPasswords());
            work.getDockerEnvironment().set(getDockerEnvironment());
        });
    }
}
