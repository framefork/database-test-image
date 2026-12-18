package org.framefork.database.test.image.gradle;

import org.framefork.database.test.image.gradle.internal.TestImageWorkAction;
import org.gradle.api.provider.Property;
import org.gradle.api.provider.SetProperty;
import org.gradle.api.tasks.Internal;
import org.gradle.api.tasks.TaskAction;
import org.gradle.api.tasks.UntrackedTask;

/**
 * Checks an image without production and without Docker: the configuration, the files it names, the references, the archive folders, and whether the
 * committed working directory is what a build writes. Its worker class path holds no JDBC driver.
 */
@UntrackedTask(because = "Checks that the working directory holds no extra files, which no input declaration covers, and is cheap to run")
public abstract class ValidateTestImage extends AbstractTestImageTask
{

    /** The connections that have a password, which decides the sign-in mode of a Cloud SQL connection. Never the passwords themselves. */
    @Internal
    public abstract SetProperty<String> getConnectionsWithPassword();

    /** The tasks that build the image, named when the working directory holds no earlier build. */
    @Internal
    public abstract Property<String> getBuildCommand();

    @TaskAction
    public void validate()
    {
        submit(TestImageWorkAction.VALIDATE, work -> {
            work.getConnectionsWithPassword().set(getConnectionsWithPassword());
            work.getBuildCommand().set(getBuildCommand());
        });
    }
}
