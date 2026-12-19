package org.framefork.database.test.image.gradle.internal;

import org.framefork.database.test.image.TestImageLog;
import org.gradle.api.logging.Logger;
import org.gradle.api.logging.Logging;

/**
 * Sends the progress of the module to Gradle's log: steps at the lifecycle level, warnings as warnings, and the output of {@code docker} at the info level,
 * which {@code --info} shows.
 */
final class GradleTestImageLog implements TestImageLog
{

    private static final Logger LOGGER = Logging.getLogger(GradleTestImageLog.class);

    private final String prefix;

    GradleTestImageLog(String taskPath)
    {
        this.prefix = "[" + taskPath + "] ";
    }

    @Override
    public void info(String message)
    {
        LOGGER.lifecycle(prefix + message);
    }

    @Override
    public void warn(String message)
    {
        LOGGER.warn(prefix + "Warning: " + message);
    }

    @Override
    public void output(String line)
    {
        LOGGER.info(prefix + "docker: " + line);
    }
}
