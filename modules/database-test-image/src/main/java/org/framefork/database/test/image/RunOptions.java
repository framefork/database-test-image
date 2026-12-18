package org.framefork.database.test.image;

import java.time.Clock;
import java.util.Map;
import java.util.Objects;
import java.util.TreeSet;
import org.jspecify.annotations.Nullable;

/**
 * What a build or an archive run needs besides the configuration: the secrets, and the parts of the environment that a build tool controls.
 *
 * @param passwords the password of each connection that has one, by connection name; {@link #toString()} shows only the names
 * @param log receives the progress
 * @param driverClassLoader loads the JDBC drivers and the Cloud SQL connector, which the library never bundles
 * @param docker how to run the {@code docker} program
 * @param clock gives the time of the build, which the tag holds and the archive rules count from
 */
public record RunOptions(Map<String, String> passwords, TestImageLog log, ClassLoader driverClassLoader, Docker docker, Clock clock)
{

    public RunOptions
    {
        passwords = Map.copyOf(passwords);
        Objects.requireNonNull(log, "log");
        Objects.requireNonNull(driverClassLoader, "driverClassLoader");
        Objects.requireNonNull(docker, "docker");
        Objects.requireNonNull(clock, "clock");
    }

    /** The drivers from the thread's context class loader, {@code docker} from this process's {@code PATH} and environment, and the system clock. */
    public static RunOptions of(Map<String, String> passwords, TestImageLog log)
    {
        ClassLoader context = Thread.currentThread().getContextClassLoader();
        return new RunOptions(passwords, log, context != null ? context : RunOptions.class.getClassLoader(), Docker.fromProcess(), Clock.systemUTC());
    }

    public RunOptions withPasswords(Map<String, String> passwords)
    {
        return new RunOptions(passwords, log, driverClassLoader, docker, clock);
    }

    public RunOptions withDriverClassLoader(ClassLoader driverClassLoader)
    {
        return new RunOptions(passwords, log, driverClassLoader, docker, clock);
    }

    public RunOptions withDocker(Docker docker)
    {
        return new RunOptions(passwords, log, driverClassLoader, docker, clock);
    }

    public RunOptions withClock(Clock clock)
    {
        return new RunOptions(passwords, log, driverClassLoader, docker, clock);
    }

    @Override
    public String toString()
    {
        return "RunOptions[passwords for " + new TreeSet<>(passwords.keySet()) + ", driverClassLoader=" + driverClassLoader + ", docker=" + docker + ", clock=" + clock + "]";
    }

    /**
     * The {@code docker} program.
     *
     * <p>Docker reads its server, its builders and its registry credentials from the environment ({@code DOCKER_HOST}, {@code DOCKER_CONFIG}). A build tool
     * whose process outlives the shell that started it passes the environment of the current invocation here.
     *
     * @param executable {@code docker}, looked up on the {@code PATH} of the environment, or a path
     * @param environment the whole environment of the program, or null for this process's own
     */
    public record Docker(String executable, @Nullable Map<String, String> environment)
    {

        public Docker
        {
            Objects.requireNonNull(executable, "executable");
            environment = environment == null ? null : Map.copyOf(environment);
        }

        /** {@code docker} on this process's {@code PATH}, with this process's environment. */
        public static Docker fromProcess()
        {
            return new Docker("docker", null);
        }

        /** The environment can hold credentials, so only its size shows. */
        @Override
        public String toString()
        {
            return "Docker[executable=" + executable + ", environment=" + (environment == null ? "this process's" : environment.size() + " variables") + "]";
        }
    }
}
