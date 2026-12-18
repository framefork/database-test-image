package org.framefork.database.test.image.gradle;

import org.framefork.database.test.image.gradle.internal.TestImageLock;
import org.framefork.database.test.image.gradle.internal.TestImageWorkAction;
import org.gradle.api.provider.MapProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Internal;
import org.gradle.api.tasks.TaskAction;
import org.gradle.api.tasks.UntrackedTask;

/**
 * Moves the migrations that the archive rules of an image select, after it checked them against every production history; builds nothing. The source and
 * target folders are no declared outputs: Gradle would create them before the task runs, and a rollback removes a target folder that the run created.
 */
@UntrackedTask(because = "Reads the migration histories of production, which are no task inputs")
public abstract class ArchiveMigrations extends AbstractTestImageTask
{

    /** The password of each connection that has one, read when the task runs. */
    @Internal
    public abstract MapProperty<String, String> getPasswords();

    /** Serializes the builds and archive runs of the whole Gradle build. */
    @Internal
    public abstract Property<TestImageLock> getLock();

    @TaskAction
    public void archive()
    {
        submit(TestImageWorkAction.ARCHIVE, work -> work.getPasswords().set(getPasswords()));
    }
}
