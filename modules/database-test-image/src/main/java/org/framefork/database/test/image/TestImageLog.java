package org.framefork.database.test.image;

/**
 * Receives the progress of a run. A build tool passes each kind to its own log level.
 *
 * <p>The library calls it from the thread that runs the operation.
 */
public interface TestImageLog
{

    /** A step of the run, such as the image name and tag, or a file that changed. */
    void info(String message);

    /** Something the user should look at that does not stop the run. */
    void warn(String message);

    /** A line that the {@code docker} program printed, useful when a build fails. */
    void output(String line);
}
