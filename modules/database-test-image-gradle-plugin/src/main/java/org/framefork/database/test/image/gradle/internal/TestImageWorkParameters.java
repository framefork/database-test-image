package org.framefork.database.test.image.gradle.internal;

import org.framefork.database.test.image.TestImagesConfiguration;
import org.gradle.api.provider.MapProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.provider.SetProperty;
import org.gradle.workers.WorkParameters;

/** The parameters of {@link TestImageWorkAction}. Passwords and the environment are read when the task runs and never stored. */
public interface TestImageWorkParameters extends WorkParameters
{

    /** {@link TestImageWorkAction#BUILD}, {@link TestImageWorkAction#ARCHIVE} or {@link TestImageWorkAction#VALIDATE}. */
    Property<String> getOperation();

    Property<String> getTaskPath();

    Property<String> getImageName();

    Property<TestImagesConfiguration> getConfiguration();

    Property<Boolean> getPush();

    MapProperty<String, String> getPasswords();

    /** For {@code validate}: the tasks that build the image, named when the working directory holds no earlier build. */
    Property<String> getBuildCommand();

    /** For {@code validate}, which gets no password: the connections that have one. */
    SetProperty<String> getConnectionsWithPassword();

    MapProperty<String, String> getDockerEnvironment();
}
