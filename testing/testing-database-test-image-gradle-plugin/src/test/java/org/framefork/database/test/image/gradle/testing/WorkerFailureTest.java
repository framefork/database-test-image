package org.framefork.database.test.image.gradle.testing;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.file.Path;
import org.gradle.testkit.runner.BuildResult;
import org.gradle.testkit.runner.TaskOutcome;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Failures of the worker. Gradle closes the worker's class loader when the work ends, and when it then fails to serialize an exception of a driver, it
 * prints BUILD FAILED and exits with 0. No Docker needed.
 */
class WorkerFailureTest
{

    private static final String LINK_FAILURE = "Communications link failure";

    private static final String PASSWORD = "secret-of-the-worker-test";

    @TempDir
    Path dir;

    /** The exit code is the Gradle client's, which TestKit does not run, so the build runs in a process of its own. */
    @ParameterizedTest
    @ValueSource(strings = {"buildShopTestImage", "archiveShopMigrations"})
    void theProcessExitsWithOneWhenTheDatabaseCannotBeReached(String task) throws Exception
    {
        try (Socket reserved = reservedPort()) {
            ConsumerBuild.ProcessResult result = consumer(reserved).buildInProcessOfItsOwn(task, task.startsWith("build") ? "--no-push" : "--stacktrace");

            assertThat(result.exitCode()).as(result.output()).isEqualTo(1);
            assertThat(result.output()).contains("BUILD FAILED", LINK_FAILURE).doesNotContain("NoClassDefFoundError", PASSWORD, "Cloud SQL Admin API");
        }
    }

    @Test
    void anUnreachableDatabaseFailsTheBuildWithTheMessageOfTheDriver() throws Exception
    {
        try (Socket reserved = reservedPort()) {
            BuildResult result = consumer(reserved).buildAndFail("buildShopTestImage", "--no-push");

            assertThat(result.task(":buildShopTestImage").getOutcome()).isEqualTo(TaskOutcome.FAILED);
            assertThat(result.getOutput()).contains(LINK_FAILURE, "java.net.ConnectException: Connection refused").doesNotContain("NoClassDefFoundError", PASSWORD);
        }
    }

    @Test
    void aFailedValidationExitsWithOne() throws Exception
    {
        try (Socket reserved = reservedPort()) {
            ConsumerBuild.ProcessResult result = consumer(reserved).buildInProcessOfItsOwn("validateShopTestImage");

            assertThat(result.exitCode()).as(result.output()).isEqualTo(1);
            assertThat(result.output()).contains("BUILD FAILED", "> The image shop is not valid:", PluginConfigurationTest.NO_WORKING_DIRECTORY);
        }
    }

    /**
     * The Cloud SQL connector loads in the worker and reads its credentials. The credentials file is invalid, so the connector fails before it calls any
     * Google service.
     */
    @Test
    void theCloudSqlConnectorLoadsInTheWorker()
    {
        ConsumerBuild build = PluginConfigurationTest.files(new ConsumerBuild(dir).settings().buildScript("", PluginConfigurationTest.KOTLIN_DSL
            .replace("connection = \"shopProduction\"", "connection = \"shopSkProduction\"")
            .replace("appliedOn(\"shopProduction\")", "")));

        BuildResult result = build.buildAndFail("buildShopTestImage", "--no-push");

        assertThat(result.task(":buildShopTestImage").getOutcome()).isEqualTo(TaskOutcome.FAILED);
        assertThat(result.getOutput()).contains("Connection shopSkProduction: cannot connect", "Unable to load GoogleCredentials from file").doesNotContain("ClassNotFoundException", "NoClassDefFoundError", "No suitable driver", "Cloud SQL Admin API");
    }

    /**
     * Without a user name, the build looks for the Google account in the connection's credentials file, which names none. The build fails before the Cloud
     * SQL connector starts, so nothing reaches Google.
     */
    @Test
    void aCloudSqlConnectionWithoutAUserNameNeedsAnAccountInItsCredentials()
    {
        ConsumerBuild build = PluginConfigurationTest.files(new ConsumerBuild(dir).settings().buildScript("", PluginConfigurationTest.KOTLIN_DSL
            .replace("connection = \"shopProduction\"", "connection = \"shopSkProduction\"")
            .replace("appliedOn(\"shopProduction\")", "")
            .replaceFirst("username = \"reader\"(\\s+ipType)", "$1")));

        BuildResult result = build.buildAndFail("buildShopTestImage", "--no-push");

        assertThat(result.task(":buildShopTestImage").getOutcome()).isEqualTo(TaskOutcome.FAILED);
        assertThat(result.getOutput())
            .contains("Connection shopSkProduction: the connection names no user, and the Google account of its IAM authentication cannot be found: the credentials"
                + " file " + dir.resolve("invalid-credentials.json") + " names no account e-mail. Set the connection's username to skip this lookup")
            .doesNotContain("Cloud SQL Admin API");
    }

    /** A port that refuses connections, and that nothing else can listen on as long as the socket is open: bound, but not listening. */
    private static Socket reservedPort() throws IOException
    {
        Socket socket = new Socket();
        socket.bind(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0));
        return socket;
    }

    private ConsumerBuild consumer(Socket reserved)
    {
        // Only the unreachable JDBC connection, so the failure is the driver's.
        return PluginConfigurationTest.files(new ConsumerBuild(dir).settings().buildScript("", PluginConfigurationTest.KOTLIN_DSL.replace("appliedOn(\"shopSkProduction\", \"shop_sk\")", "")))
            .environment("SHOP_DB_URL", "jdbc:mysql://127.0.0.1:%d/shop".formatted(reserved.getLocalPort()))
            .environment("SHOP_DB_PASSWORD", PASSWORD);
    }
}
