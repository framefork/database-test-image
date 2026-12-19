package org.framefork.database.test.image.gradle.testing;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.framefork.database.test.image.internal.archive.FlywayChecksum;
import org.gradle.testkit.runner.BuildResult;
import org.gradle.testkit.runner.TaskOutcome;
import org.gradle.tooling.BuildCancelledException;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.testcontainers.mysql.MySQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * A consumer that reads an invented MySQL production database by URL: a real {@code --no-push} build, archive runs, the configuration cache with the
 * password from the environment, the environment of {@code docker} in a reused daemon, and the lock between two images.
 */
class MySqlConsumerTest
{

    private static final String ROOT_PASSWORD = "root-of-the-test";
    private static final String READER_PASSWORD = "reader-secret-of-the-test";
    private static final String CONTROL = "reader-of-the-plugin-test";
    private static final String REPOSITORY = "localhost/database-test-image-gradle-test/shop-mysql";

    private static final Map<String, String> MIGRATIONS = Map.of(
        "V202401010000__orders.sql", "CREATE TABLE orders (id int PRIMARY KEY);\n",
        "V202402010000__currencies.sql", "CREATE TABLE currencies (code char(3) PRIMARY KEY);\n",
        "V202403010000__trigger.sql", "CREATE TRIGGER orders_check BEFORE INSERT ON orders FOR EACH ROW SET NEW.id = NEW.id;\n");

    private static MySQLContainer source;

    @TempDir
    Path dir;

    @BeforeAll
    static void start() throws SQLException
    {
        source = new MySQLContainer(DockerImageName.parse("mysql:8.4.10").asCompatibleSubstituteFor("mysql"));
        source.withTmpFs(Map.of("/var/lib/mysql", "rw"));
        source.withLabel("purpose", "database-test-image-gradle-plugin-test");
        source.withDatabaseName("shop");
        source.withPassword(ROOT_PASSWORD);
        source.start();
        try (Connection root = DriverManager.getConnection(source.getJdbcUrl(), "root", ROOT_PASSWORD); Statement statement = root.createStatement()) {
            statement.execute("CREATE TABLE shop.orders (id int PRIMARY KEY)");
            statement.execute("CREATE TABLE shop.currencies (code char(3) PRIMARY KEY)");
            statement.execute("INSERT INTO shop.currencies VALUES ('CZK'), ('EUR')");
            statement.execute("CREATE TRIGGER shop.orders_check BEFORE INSERT ON shop.orders FOR EACH ROW SET NEW.id = NEW.id");
            statement.execute("CREATE TABLE shop.flyway_schema_history (installed_rank int PRIMARY KEY, version varchar(50), description varchar(200) NOT NULL,"
                + " type varchar(20) NOT NULL, script varchar(1000) NOT NULL, checksum int, installed_by varchar(100) NOT NULL,"
                + " installed_on timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP, execution_time int NOT NULL, success tinyint(1) NOT NULL)");
            int rank = 0;
            for (String file : MIGRATIONS.keySet().stream().sorted().toList()) {
                rank++;
                String version = file.substring(1, file.indexOf("__"));
                statement.execute("INSERT INTO shop.flyway_schema_history (installed_rank, version, description, type, script, checksum, installed_by, execution_time, success)"
                    + " VALUES (" + rank + ", '" + version + "', 'm', 'SQL', '" + file + "', " + checksum(MIGRATIONS.get(file)) + ", 'deploy', 10, 1)");
            }
            // Without the global SELECT and the TRIGGER privilege, so schema-dump warns.
            statement.execute("CREATE USER '" + CONTROL + "'@'%' IDENTIFIED BY '" + READER_PASSWORD + "'");
            statement.execute("GRANT SELECT, SHOW VIEW ON shop.* TO '" + CONTROL + "'@'%'");
        }
    }

    @AfterAll
    static void stop() throws IOException, InterruptedException
    {
        source.close();
        // Only the real build makes images; the others use a fake docker, but remove whatever a broken test left.
        Docker.removeImages(REPOSITORY);
        Docker.removeImages(REPOSITORY + "-copy");
    }

    @Test
    void aBuildWithoutPushLoadsTheImageWritesTheTagAndMovesTheMigrations() throws Exception
    {
        ConsumerBuild build = consumer("");
        try {
            BuildResult result = build.build("buildShopTestImage", "--no-push");

            assertThat(result.task(":buildShopTestImage").getOutcome()).isEqualTo(TaskOutcome.SUCCESS);
            String tag = tag(build);
            assertThat(result.getOutput()).contains("[:buildShopTestImage] Image: " + REPOSITORY + ":" + tag, "SHOW GRANTS lists no TRIGGER privilege on the schema shop")
                .doesNotContain(READER_PASSWORD, ROOT_PASSWORD);
            assertThat(Docker.run("image", "inspect", "--format", "{{.Id}}", REPOSITORY + ":" + tag).exitCode()).isZero();
            assertThat(migrations(build, "migration")).containsExactly("V202403010000__trigger.sql");
            assertThat(migrations(build, "archive")).containsExactly("V202401010000__orders.sql", "V202402010000__currencies.sql");

            BuildResult validate = build.build("validateShopTestImage");
            assertThat(validate.task(":validateShopTestImage").getOutcome()).isEqualTo(TaskOutcome.SUCCESS);
            assertThat(validate.getOutput()).contains("[:validateShopTestImage] Test image shop: configuration and working directory are up to date (tag " + tag + ")");
        } finally {
            Docker.removeImages(REPOSITORY);
        }
    }

    @Test
    void anArchiveRunMovesTheMigrationsBeforeProcessResourcesCopiesThem()
    {
        ConsumerBuild build = consumer("");

        BuildResult result = build.build("processResources", "archiveShopMigrations");

        assertThat(result.task(":archiveShopMigrations").getOutcome()).isEqualTo(TaskOutcome.SUCCESS);
        assertThat(build.exists("build/resources/main/db/archive/V202401010000__orders.sql")).isTrue();
        assertThat(build.exists("build/resources/main/db/migration/V202401010000__orders.sql")).isFalse();
        assertThat(build.exists("build/resources/main/db/migration/V202403010000__trigger.sql")).isTrue();
    }

    @Test
    void theConfigurationCacheHoldsNoPasswordAndTheNextRunReadsTheNewOne() throws IOException
    {
        ConsumerBuild build = consumer("");
        // Unencrypted, or a search of the entries would find nothing at all.
        String[] arguments = {"archiveShopMigrations", ConsumerBuild.CONFIGURATION_CACHE[0], ConsumerBuild.CONFIGURATION_CACHE[1],
            "-Dorg.gradle.internal.configuration-cache.encryption=false"};

        assertThat(build.build(arguments).task(":archiveShopMigrations").getOutcome()).isEqualTo(TaskOutcome.SUCCESS);
        assertThat(ConsumerBuild.filesWith(build.dir.resolve(".gradle/configuration-cache"), CONTROL)).as("the search finds the user name").isNotEmpty();
        assertThat(ConsumerBuild.filesWith(build.dir.resolve(".gradle/configuration-cache"), READER_PASSWORD)).isEmpty();

        BuildResult result = build.environment("SHOP_DB_PASSWORD", "a-wrong-password").buildAndFail(arguments);

        assertThat(result.getOutput()).contains("Reusing configuration cache.", "Access denied for user").doesNotContain("a-wrong-password");
    }

    /** A Gradle daemon outlives the shell that started it; each build passes the environment of its own invocation to {@code docker}. */
    @Test
    void dockerRunsWithTheEnvironmentOfEachInvocation() throws IOException
    {
        ConsumerBuild build = consumer("");
        Path fakeDocker = build.fakeDocker();
        build.environment("PATH", fakeDocker + ":" + System.getenv("PATH"));

        build.environment("DOCKER_CONFIG", "/first/docker/config").build("buildShopTestImage", "--no-push", ConsumerBuild.CONFIGURATION_CACHE[0],
            ConsumerBuild.CONFIGURATION_CACHE[1]);
        BuildResult second = build.environment("DOCKER_CONFIG", "/second/docker/config").build("buildShopTestImage", "--no-push",
            ConsumerBuild.CONFIGURATION_CACHE[0], ConsumerBuild.CONFIGURATION_CACHE[1]);

        assertThat(second.getOutput()).contains("Reusing configuration cache.");
        assertThat(Files.readAllLines(build.dir.resolve("docker-calls.txt"))).filteredOn(line -> line.startsWith("image ls"))
            .containsExactly("image ls DOCKER_CONFIG=/first/docker/config", "image ls DOCKER_CONFIG=/second/docker/config");
    }

    @Test
    void twoImagesNeverBuildAtTheSameTimeAndTheAggregateTakesNoPush() throws IOException
    {
        ConsumerBuild build = consumer("""
                register("shopCopy") {
                    databases {
                        register("shop") {
                            connection = "shopProduction"
                            schema { include("orders"); kinds = setOf("TABLE", "TRIGGER") }
                            data { table("flyway_schema_history") { migrationHistory = true } }
                        }
                    }
                    image {
                        repository = "%s-copy"
                        base = "mysql:8.4.10"
                    }
                    credentials { user = "test"; password = "test"; database = "shop" }
                    workingDirectory = layout.projectDirectory.dir("src/test/docker/shop-copy")
                    references {
                        constant("src/test/java/com/example/IntegrationTestBase.java", "MYSQL_COPY_IMAGE_TAG")
                    }
                }
            """.formatted(REPOSITORY));
        Path fakeDocker = build.fakeDocker();
        build.environment("PATH", fakeDocker + ":" + System.getenv("PATH")).environment("FAKE_BUILD_SECONDS", "3");

        BuildResult result = build.build("buildTestImages", "--no-push", "--parallel");

        assertThat(result.task(":buildShopTestImage").getOutcome()).isEqualTo(TaskOutcome.SUCCESS);
        assertThat(result.task(":buildShopCopyTestImage").getOutcome()).isEqualTo(TaskOutcome.SUCCESS);
        List<String> builds = Files.readAllLines(build.dir.resolve("docker-calls.txt")).stream().filter(line -> line.startsWith("start ") || line.startsWith("end ")).toList();
        assertThat(builds).hasSize(4);
        assertThat(builds.get(0)).startsWith("start ").contains("--load");
        assertThat(builds.get(1)).startsWith("end ");
        assertThat(builds.get(2)).startsWith("start ").contains("--load");
        assertThat(builds.get(3)).startsWith("end ");
        assertThat(Long.parseLong(builds.get(2).split(" ")[1])).isGreaterThanOrEqualTo(Long.parseLong(builds.get(1).split(" ")[1]));
    }

    /**
     * An IDE cancels a build through the Tooling API. The worker runs in the daemon in a class loader of its own, and the cancel must still stop the
     * {@code docker} program, which would otherwise build on after the build ended.
     */
    @Test
    void aCancelStopsTheDockerProgramOfTheWorker() throws Exception
    {
        ConsumerBuild build = consumer("");
        Path fakeDocker = build.fakeDocker();
        build.environment("PATH", fakeDocker + ":" + System.getenv("PATH")).environment("FAKE_BUILD_SECONDS", "600");
        String referenceBefore = build.read("src/test/java/com/example/IntegrationTestBase.java");

        ConsumerBuild.CancelledBuild result = build.buildAndCancel(line -> line.startsWith("start "), "buildShopTestImage", "--no-push");

        assertThat(result.failure()).as(result.output()).isInstanceOf(BuildCancelledException.class);
        List<String> calls = Files.readAllLines(build.dir.resolve("docker-calls.txt"));
        long pid = Long.parseLong(calls.stream().filter(line -> line.startsWith("start ")).findFirst().orElseThrow().split(" ")[2]);
        Optional<ProcessHandle> docker = ProcessHandle.of(pid);
        try {
            if (docker.isPresent()) {
                docker.get().onExit().get(30, TimeUnit.SECONDS);
            }
        } finally {
            // A failed test leaves no sleeping program behind.
            docker.ifPresent(process -> {
                process.descendants().forEach(ProcessHandle::destroyForcibly);
                process.destroyForcibly();
            });
        }
        // The termination signal comes from the worker, which the cancel interrupted; a daemon that merely exited would leave the program running.
        assertThat(Files.readAllLines(build.dir.resolve("docker-calls.txt"))).contains("terminated").noneMatch(line -> line.startsWith("end "));
        // Gradle reports a cancel with its own message, in place of the worker's.
        assertThat(result.output()).contains("Build cancelled while executing task ':buildShopTestImage'").doesNotContain(READER_PASSWORD);
        assertThat(build.read("src/test/java/com/example/IntegrationTestBase.java")).isEqualTo(referenceBefore);
        assertThat(migrations(build, "migration")).hasSize(MIGRATIONS.size());
    }

    private ConsumerBuild consumer(String moreImages)
    {
        ConsumerBuild build = new ConsumerBuild(dir).settings().buildScript("java", """
            databaseTestImages {
                connections {
                    mysql("shopProduction") {
                        jdbc {
                            url = providers.environmentVariable("SHOP_DB_URL")
                            username = "%s"
                            password = providers.environmentVariable("SHOP_DB_PASSWORD")
                        }
                    }
                }
                images {
                    register("shop") {
                        databases {
                            register("shop") {
                                connection = "shopProduction"
                                // The reader may not see routines, so the kinds leave them out.
                                schema { include("orders", "currencies"); kinds = setOf("TABLE", "TRIGGER") }
                                data {
                                    table("currencies")
                                    table("flyway_schema_history") { migrationHistory = true }
                                }
                            }
                        }
                        image {
                            repository = "%s"
                            base = "mysql:8.4.10"
                        }
                        credentials { user = "test"; password = "test"; database = "shop" }
                        workingDirectory = layout.projectDirectory.dir("src/test/docker/shop")
                        references {
                            constant("src/test/java/com/example/IntegrationTestBase.java", "MYSQL_IMAGE_TAG")
                        }
                        archive {
                            rule {
                                source = layout.projectDirectory.dir("src/main/resources/db/migration")
                                target = layout.projectDirectory.dir("src/main/resources/db/archive")
                                olderThan = "1 month"
                            }
                        }
                    }
            %s
                }
            }
            """.formatted(CONTROL, REPOSITORY, moreImages));
        build.write("src/test/java/com/example/IntegrationTestBase.java", """
            package com.example;

            class IntegrationTestBase {
                static final String MYSQL_IMAGE_TAG = "old";
                static final String MYSQL_COPY_IMAGE_TAG = "old";
            }
            """);
        MIGRATIONS.forEach((file, content) -> build.write("src/main/resources/db/migration/" + file, content));
        return build.environment("SHOP_DB_URL", source.getJdbcUrl()).environment("SHOP_DB_PASSWORD", READER_PASSWORD);
    }

    private static String tag(ConsumerBuild build)
    {
        Matcher matcher = Pattern.compile("MYSQL_IMAGE_TAG = \"(\\d{12}-[0-9a-f]+)\"").matcher(build.read("src/test/java/com/example/IntegrationTestBase.java"));
        assertThat(matcher.find()).isTrue();
        return matcher.group(1);
    }

    private static List<String> migrations(ConsumerBuild build, String folder) throws IOException
    {
        try (var files = Files.list(build.dir.resolve("src/main/resources/db/" + folder))) {
            return new ArrayList<>(files.map(file -> file.getFileName().toString()).sorted().toList());
        }
    }

    private static int checksum(String content)
    {
        try {
            return FlywayChecksum.of(content.getBytes(StandardCharsets.UTF_8));
        } catch (CharacterCodingException e) {
            throw new IllegalStateException(e);
        }
    }
}
