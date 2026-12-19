package org.framefork.database.test.image.gradle.internal;

import java.util.List;
import java.util.Map;
import java.util.Set;
import org.framefork.database.test.image.DatabaseTestImages;
import org.framefork.database.test.image.RunOptions;
import org.framefork.database.test.image.TestImageException;
import org.framefork.database.test.image.TestImagesConfiguration;
import org.gradle.api.GradleException;
import org.gradle.workers.WorkAction;

/**
 * Runs one operation of the module in the isolated class loader of the worker class path, which holds the module and, for a build or an archive run, the
 * JDBC drivers and the Cloud SQL connector. The module loads the drivers by name from that class loader.
 */
public abstract class TestImageWorkAction implements WorkAction<TestImageWorkParameters>
{

    public static final String BUILD = "build";
    public static final String ARCHIVE = "archive";
    public static final String VALIDATE = "validate";

    @Override
    public void execute()
    {
        TestImageWorkParameters parameters = getParameters();
        GradleTestImageLog log = new GradleTestImageLog(parameters.getTaskPath().get());
        ClassLoader classLoader = getClass().getClassLoader();
        Workers.withContextClassLoader(classLoader, () -> {
            GradleTestImageLog.Capture capture = log.capture();
            try {
                run(parameters, log, classLoader);
            } catch (TestImageException e) {
                throw new GradleException(String.join("\n", e.problems()), e.getCause());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                // The module's message says what stays and what was undone, which depends on the stage the run had reached.
                String stage = e.getMessage();
                throw new GradleException("The run of " + parameters.getTaskPath().get() + " was cancelled" + (stage == null ? "" : ": " + stage), e);
            } finally {
                capture.close();
            }
        });
    }

    private static void run(TestImageWorkParameters parameters, GradleTestImageLog log, ClassLoader classLoader) throws InterruptedException
    {
        String image = parameters.getImageName().get();
        String operation = parameters.getOperation().get();
        if (operation.equals(VALIDATE)) {
            TestImagesConfiguration configuration = withSignInModes(parameters.getConfiguration().get(), parameters.getConnectionsWithPassword().get());
            List<String> problems = DatabaseTestImages.validate(configuration, image, log, parameters.getBuildCommand().get());
            if (!problems.isEmpty()) {
                throw new GradleException("The image " + image + " is not valid:\n" + String.join("\n", problems));
            }
            return;
        }
        // The configuration leaves the sign-in mode of Cloud SQL connections unknown, so the module decides it by the passwords.
        TestImagesConfiguration configuration = parameters.getConfiguration().get();
        Map<String, String> environment = parameters.getDockerEnvironment().getOrElse(Map.of());
        RunOptions options = RunOptions.of(parameters.getPasswords().get(), log)
            .withDriverClassLoader(classLoader)
            .withDocker(new RunOptions.Docker("docker", environment.isEmpty() ? null : environment));
        switch (operation) {
            case BUILD -> DatabaseTestImages.build(configuration, image, parameters.getPush().get(), options);
            case ARCHIVE -> DatabaseTestImages.archive(configuration, image, options);
            default -> throw new IllegalArgumentException("Unknown operation " + operation);
        }
    }

    /**
     * A Cloud SQL connection with a password signs in with it. Without one, {@code validate} cannot tell IAM authentication from a password variable that
     * this machine does not set, as in CI, so the sign-in mode stays unknown and the module skips the checks that depend on it.
     */
    static TestImagesConfiguration withSignInModes(TestImagesConfiguration configuration, Set<String> connectionsWithPassword)
    {
        List<TestImagesConfiguration.Connection> connections = configuration.connections().stream()
            .<TestImagesConfiguration.Connection>map(connection -> connection instanceof TestImagesConfiguration.CloudSql cloudSql
                && connectionsWithPassword.contains(cloudSql.name())
                ? new TestImagesConfiguration.CloudSql(cloudSql.name(), cloudSql.engine(), cloudSql.instance(), cloudSql.username(), false, cloudSql.ipType(),
                    cloudSql.credentialsFile(), cloudSql.impersonateServiceAccount(), cloudSql.database(), cloudSql.timeouts())
                : connection)
            .toList();
        return new TestImagesConfiguration(connections, configuration.images());
    }
}
