package org.framefork.database.test.image.gradle.internal;

import java.util.Set;
import org.framefork.database.test.image.TestImagesConfiguration;

/** Opens the package-private parts of {@link TestImageWorkAction} to the tests of the plugin package. */
public final class TestImageWorkActionAccess
{

    private TestImageWorkActionAccess()
    {
    }

    public static TestImagesConfiguration withSignInModes(TestImagesConfiguration configuration, Set<String> connectionsWithPassword)
    {
        return TestImageWorkAction.withSignInModes(configuration, connectionsWithPassword);
    }
}
