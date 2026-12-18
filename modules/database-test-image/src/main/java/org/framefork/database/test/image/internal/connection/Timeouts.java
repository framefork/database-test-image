package org.framefork.database.test.image.internal.connection;

import java.time.Duration;

/**
 * How long a production database may make a build wait.
 *
 * @param statement the longest a single statement may run
 * @param lock the longest a statement may wait for a lock that another session holds
 * @param connect the longest opening the connection, the login included, may take
 */
public record Timeouts(Duration statement, Duration lock, Duration connect)
{

    public static final Timeouts DEFAULTS = new Timeouts(Duration.ofSeconds(15), Duration.ofSeconds(10), Duration.ofSeconds(30));

    public Timeouts
    {
        for (Duration duration : new Duration[] {statement, lock, connect}) {
            if (duration.isNegative() || duration.toMillis() == 0) {
                throw new IllegalArgumentException("A timeout must be at least one millisecond, not " + duration);
            }
        }
    }

    /**
     * How long the driver waits for any answer before it gives up on the connection. It is the backstop for statements that the server's own limits do not
     * cover, such as MySQL's {@code SHOW CREATE}, so it is longer than any limit the server enforces.
     */
    Duration socket()
    {
        return (statement.compareTo(lock) >= 0 ? statement : lock).plus(connect);
    }
}
