package org.framefork.database.test.image.gradle.testing;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.framefork.database.test.image.internal.archive.FlywayChecksum;
import org.gradle.testkit.runner.BuildResult;
import org.gradle.testkit.runner.TaskOutcome;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/** A consumer that reads an invented PostgreSQL production database by URL, with a real {@code --no-push} build. */
class PostgresConsumerTest
{

    private static final String READER_PASSWORD = "reader-secret-of-the-postgres-test";
    private static final String REPOSITORY = "localhost/database-test-image-gradle-test/billing-postgres";
    private static final String MIGRATION = "CREATE TABLE invoices (id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY);\n";

    private static PostgreSQLContainer source;

    @TempDir
    Path dir;

    @BeforeAll
    static void start() throws SQLException, CharacterCodingException
    {
        source = new PostgreSQLContainer(DockerImageName.parse("postgres:18.7").asCompatibleSubstituteFor("postgres"));
        source.withTmpFs(Map.of("/var/lib/postgresql", "rw"));
        source.withLabel("purpose", "database-test-image-gradle-plugin-test");
        source.withDatabaseName("billing");
        source.start();
        try (Connection owner = DriverManager.getConnection(source.getJdbcUrl(), source.getUsername(), source.getPassword()); Statement statement = owner.createStatement()) {
            statement.execute("CREATE SCHEMA billing");
            statement.execute("CREATE TABLE billing.invoices (id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY, total numeric(12, 2) NOT NULL)");
            statement.execute("CREATE TABLE billing.currencies (code char(3) PRIMARY KEY)");
            statement.execute("INSERT INTO billing.currencies VALUES ('CZK'), ('EUR')");
            statement.execute("CREATE TABLE billing.flyway_schema_history (installed_rank int PRIMARY KEY, version varchar(50), description varchar(200) NOT NULL,"
                + " type varchar(20) NOT NULL, script varchar(1000) NOT NULL, checksum int, installed_by varchar(100) NOT NULL,"
                + " installed_on timestamp NOT NULL DEFAULT now(), execution_time int NOT NULL, success boolean NOT NULL)");
            statement.execute("INSERT INTO billing.flyway_schema_history (installed_rank, version, description, type, script, checksum, installed_by, execution_time, success)"
                + " VALUES (1, '202401010000', 'invoices', 'SQL', 'V202401010000__invoices.sql', " + FlywayChecksum.of(MIGRATION.getBytes(StandardCharsets.UTF_8))
                + ", 'deploy', 10, true)");
            statement.execute("CREATE ROLE reader LOGIN PASSWORD '" + READER_PASSWORD + "'");
            statement.execute("GRANT USAGE ON SCHEMA billing TO reader");
            statement.execute("GRANT SELECT ON ALL TABLES IN SCHEMA billing TO reader");
        }
    }

    @AfterAll
    static void stop()
    {
        source.close();
    }

    @Test
    void aBuildWithoutPushLoadsTheImageAndValidatePassesAfterIt() throws Exception
    {
        ConsumerBuild build = new ConsumerBuild(dir).settings().buildScript("", """
            databaseTestImages {
                connections {
                    postgres("billingProduction") {
                        jdbc {
                            url = providers.environmentVariable("BILLING_DB_URL")
                            username = "reader"
                            password = providers.environmentVariable("BILLING_DB_PASSWORD")
                        }
                    }
                }
                images {
                    register("billing") {
                        databases {
                            register("billing") {
                                connection = "billingProduction"
                                schema { include("*") }
                                data {
                                    table("currencies")
                                    table("flyway_schema_history") { migrationHistory = true }
                                }
                            }
                        }
                        image {
                            repository = "%s"
                            base = "postgres:18.7"
                        }
                        credentials { user = "test"; password = "test"; database = "billing" }
                        workingDirectory = layout.projectDirectory.dir("src/test/docker/billing")
                        references {
                            regex("compose.yaml", ""\"^\\s+image: \\S+:(\\S+)$""\")
                        }
                    }
                }
            }
            """.formatted(REPOSITORY))
            .write("compose.yaml", "services:\n  db:\n    image: " + REPOSITORY + ":old\n")
            .environment("BILLING_DB_URL", source.getJdbcUrl())
            .environment("BILLING_DB_PASSWORD", READER_PASSWORD);
        try {
            BuildResult result = build.build("buildTestImages", "--no-push");

            assertThat(result.task(":buildBillingTestImage").getOutcome()).isEqualTo(TaskOutcome.SUCCESS);
            Matcher matcher = Pattern.compile("image: \\S+:(\\d{12}-[0-9a-f]+)\\n").matcher(build.read("compose.yaml"));
            assertThat(matcher.find()).isTrue();
            String image = REPOSITORY + ":" + matcher.group(1);
            assertThat(result.getOutput()).contains("[:buildBillingTestImage] Image: " + image).doesNotContain(READER_PASSWORD);
            assertThat(Docker.run("image", "inspect", "--format", "{{.Id}}", image).exitCode()).isZero();
            assertThat(build.read("src/test/docker/billing/init.d/20-data.sql")).contains("'CZK'", "V202401010000__invoices.sql");

            assertThat(build.build("check").task(":validateBillingTestImage").getOutcome()).isEqualTo(TaskOutcome.SUCCESS);
        } finally {
            Docker.removeImages(REPOSITORY);
        }
    }
}
