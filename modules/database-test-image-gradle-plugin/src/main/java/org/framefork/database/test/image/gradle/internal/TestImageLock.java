package org.framefork.database.test.image.gradle.internal;

import org.gradle.api.services.BuildService;
import org.gradle.api.services.BuildServiceParameters;

/**
 * A lock with one lease, which every build and archive task of the Gradle build uses, so they run one after another. It protects reference files and
 * migration folders that two images share, the buildx builder, and the machine's memory. It holds no work: a build service cannot reach an isolated worker.
 * Two Gradle processes at once are not covered.
 */
public abstract class TestImageLock implements BuildService<BuildServiceParameters.None>
{

    public static final String NAME = "databaseTestImageLock";
}
