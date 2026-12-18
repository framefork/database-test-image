package org.framefork.database.test.image.gradle.internal;

import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.SimpleFormatter;
import org.framefork.database.test.image.TestImageLog;
import org.gradle.api.logging.Logger;
import org.gradle.api.logging.Logging;

/**
 * Sends the progress of the module to Gradle's log: steps at the lifecycle level, warnings as warnings, and the output of {@code docker} at the info level,
 * which {@code --info} shows.
 *
 * <p>schema-dump reports some warnings through {@link System.Logger}, such as a MySQL user who cannot see triggers. Without a logging library on the class
 * path, that is {@code java.util.logging}, which Gradle does not show. While the work runs, {@link #capture()} sends those warnings here too.
 */
final class GradleTestImageLog implements TestImageLog
{

    private static final Logger LOGGER = Logging.getLogger(GradleTestImageLog.class);

    private static final String SCHEMA_DUMP_LOGGER = "org.framefork.schema.dump";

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

    /** Sends the warnings of schema-dump's {@code java.util.logging} loggers here, until the returned capture is closed. */
    Capture capture()
    {
        java.util.logging.Logger logger = java.util.logging.Logger.getLogger(SCHEMA_DUMP_LOGGER);
        Level level = logger.getLevel();
        boolean useParentHandlers = logger.getUseParentHandlers();
        SimpleFormatter formatter = new SimpleFormatter();
        Handler handler = new Handler()
        {
            @Override
            public void publish(LogRecord record)
            {
                if (record.getLevel().intValue() >= Level.WARNING.intValue()) {
                    warn(formatter.formatMessage(record));
                }
            }

            @Override
            public void flush()
            {
            }

            @Override
            public void close()
            {
            }
        };
        logger.setLevel(Level.WARNING);
        logger.setUseParentHandlers(false);
        logger.addHandler(handler);
        return () -> {
            logger.removeHandler(handler);
            logger.setUseParentHandlers(useParentHandlers);
            logger.setLevel(level);
        };
    }

    /** Ends a {@link #capture()}. */
    interface Capture extends AutoCloseable
    {

        @Override
        void close();
    }
}
