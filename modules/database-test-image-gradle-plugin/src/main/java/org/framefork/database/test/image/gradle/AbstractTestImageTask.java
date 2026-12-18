package org.framefork.database.test.image.gradle;

import javax.inject.Inject;
import org.framefork.database.test.image.TestImagesConfiguration;
import org.framefork.database.test.image.gradle.internal.TestImageWorkAction;
import org.framefork.database.test.image.gradle.internal.TestImageWorkParameters;
import org.gradle.api.Action;
import org.gradle.api.DefaultTask;
import org.gradle.api.file.ConfigurableFileCollection;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Classpath;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.Internal;
import org.gradle.work.DisableCachingByDefault;
import org.gradle.workers.WorkerExecutor;

/** What the tasks of one image share: the image, the whole configuration, and the class path of the isolated worker that runs the module. */
@DisableCachingByDefault(because = "Each subclass is an untracked task")
public abstract class AbstractTestImageTask extends DefaultTask
{

    /** The name of the image in {@code databaseTestImages { images { } }}. */
    @Input
    public abstract Property<String> getImageName();

    /** Every connection and every image, because some checks compare images; without passwords. */
    @Internal
    public abstract Property<TestImagesConfiguration> getConfiguration();

    /** The module and what it needs: the drivers for a build or an archive run, nothing more for {@code validate}. */
    @Classpath
    public abstract ConfigurableFileCollection getWorkerClasspath();

    // Gradle injects services into abstract getters of its managed types.
    @Inject
    @SuppressWarnings("JavaxInjectOnAbstractMethod")
    protected abstract WorkerExecutor getWorkerExecutor();

    /** Runs the operation in an isolated class loader of the worker class path. */
    protected void submit(String operation, Action<? super TestImageWorkParameters> parameters)
    {
        getWorkerExecutor().classLoaderIsolation(spec -> spec.getClasspath().from(getWorkerClasspath())).submit(TestImageWorkAction.class, work -> {
            work.getOperation().set(operation);
            work.getTaskPath().set(getPath());
            work.getImageName().set(getImageName());
            work.getConfiguration().set(getConfiguration());
            parameters.execute(work);
        });
    }
}
