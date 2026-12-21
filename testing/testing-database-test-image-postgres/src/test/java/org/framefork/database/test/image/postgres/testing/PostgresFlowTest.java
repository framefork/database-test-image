package org.framefork.database.test.image.postgres.testing;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.framefork.database.test.image.BuildResult;
import org.framefork.database.test.image.DatabaseTestImages;
import org.framefork.database.test.image.RunOptions;
import org.framefork.database.test.image.TestImageLog;
import org.framefork.database.test.image.TestImagesConfiguration;
import org.framefork.database.test.image.internal.archive.FlywayChecksum;
import org.framefork.database.test.image.manifest.Database;
import org.framefork.database.test.image.manifest.DatabaseTestImageManifest;
import org.framefork.database.test.image.manifest.Engine;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * The whole build through the public API with the real {@code docker}, loaded locally: an invented production database becomes an image, the reference holds
 * its tag, the applied migrations move, and a second build with the same content reuses the tag without building.
 */
class PostgresFlowTest
{

    private static final String PASSWORD = "source-password";

    private static final String MIGRATION = "CREATE TABLE app.currencies (code char(3) PRIMARY KEY);\n";

    @TempDir
    Path temp;

    private final List<String> images = new ArrayList<>();

    @AfterEach
    void removeImages() throws IOException, InterruptedException
    {
        for (String image : images) {
            new ProcessBuilder("docker", "image", "rm", "--force", image).redirectErrorStream(true).start().waitFor();
        }
    }

    @Test
    void aSecondBuildWithTheSameContentReusesTheTag() throws Exception
    {
        try (PostgreSQLContainer source = new PostgreSQLContainer(DockerImageName.parse("postgres:18.7").asCompatibleSubstituteFor("postgres"))) {
            source.withTmpFs(Map.of("/var/lib/postgresql", "rw"));
            source.withLabel("purpose", "database-test-image-flow-test");
            source.withDatabaseName("shop");
            source.withPassword(PASSWORD);
            source.start();
            try (Connection root = DriverManager.getConnection(source.getJdbcUrl(), source.getUsername(), PASSWORD); Statement statement = root.createStatement()) {
                prepare(statement);
            }

            Path reference = Files.writeString(temp.resolve("compose.yaml"), "services:\n  db:\n    image: registry.example.com/team/shop-postgres:old\n");
            Path migrations = Files.createDirectories(temp.resolve("db/migration"));
            Files.writeString(migrations.resolve("V202401010000__currencies.sql"), MIGRATION);
            Files.writeString(migrations.resolve("V202402010000__newest.sql"), "SELECT 1;\n");
            Path archive = temp.resolve("db/archive");

            TestImagesConfiguration configuration = configuration(source, reference, migrations, archive);
            List<String> log = new ArrayList<>();
            RunOptions options = RunOptions.of(Map.of("production", PASSWORD), log(log)).withClock(Clock.fixed(Instant.parse("2026-12-18T10:00:00Z"), ZoneOffset.UTC));

            assertThat(DatabaseTestImages.validate(configuration, "shop", log(log))).containsExactly(
                "The working directory " + temp.resolve("image") + " holds no build yet. Run DatabaseTestImages.build for the image shop once and commit the directory,"
                    + " except init.d/; until then, this check fails");

            BuildResult first = DatabaseTestImages.build(configuration, "shop", false, options);
            images.add(first.image());

            assertThat(first.reused()).isFalse();
            assertThat(Files.readString(reference)).contains("image: " + first.image() + "\n");
            assertThat(first.archivedMigrations()).hasSize(1);
            assertThat(archive.resolve("V202401010000__currencies.sql")).exists();
            assertThat(Files.readString(temp.resolve("image/database-test-image.json"))).isEqualTo("""
                {
                  "formatVersion": 1,
                  "engine": "postgres",
                  "image": {
                    "repository": "registry.example.com/team/shop-postgres",
                    "tag": "%s"
                  },
                  "credentials": {
                    "user": "test",
                    "password": "test",
                    "database": "shop"
                  },
                  "databases": [
                    {
                      "name": "app",
                      "schemaName": "app",
                      "dataTables": [
                        "currencies"
                      ],
                      "historyTables": [
                        "flyway_schema_history"
                      ]
                    }
                  ]
                }
                """.formatted(first.tag()));
            DatabaseTestImageManifest manifest = DatabaseTestImageManifest.load(temp.resolve("image"));
            assertThat(manifest.engine()).isEqualTo(Engine.POSTGRES);
            assertThat(manifest.image().reference()).isEqualTo(first.image());
            assertThat(manifest.credentials().user()).isEqualTo("test");
            assertThat(manifest.database("app")).isEqualTo(new Database("app", "app", List.of("currencies"), List.of("flyway_schema_history")));
            assertThat(DatabaseTestImages.validate(configuration, "shop", log(log))).isEmpty();
            assertThat(log).contains("info: Image: " + first.image());
            assertThat(log).anyMatch(line -> line.startsWith("output: "));

            BuildResult second = DatabaseTestImages.build(configuration, "shop", false, options.withClock(Clock.fixed(Instant.parse("2026-12-19T10:00:00Z"), ZoneOffset.UTC)));

            assertThat(second.reused()).isTrue();
            assertThat(second.tag()).isEqualTo(first.tag());
            assertThat(second.updatedReferences()).isEmpty();
            assertThat(second.archivedMigrations()).isEmpty();
            assertThat(log).contains("info: The content " + first.tag().substring(13) + " already exists as " + first.image() + "; nothing is built");
        }
    }

    private static void prepare(Statement statement) throws SQLException
    {
        statement.execute("CREATE SCHEMA app");
        statement.execute(MIGRATION);
        statement.execute("INSERT INTO app.currencies VALUES ('CZK'), ('EUR')");
        statement.execute("CREATE TABLE app.flyway_schema_history (installed_rank int PRIMARY KEY, version varchar(50), description varchar(200) NOT NULL,"
            + " type varchar(20) NOT NULL, script varchar(1000) NOT NULL, checksum int, installed_by varchar(100) NOT NULL,"
            + " installed_on timestamp NOT NULL DEFAULT now(), execution_time int NOT NULL, success boolean NOT NULL)");
        statement.execute("INSERT INTO app.flyway_schema_history (installed_rank, version, description, type, script, checksum, installed_by, execution_time, success)"
            + " VALUES (1, '202401010000', 'currencies', 'SQL', 'V202401010000__currencies.sql', " + checksum(MIGRATION) + ", 'deploy', 10, true),"
            + " (2, '202402010000', 'newest', 'SQL', 'V202402010000__newest.sql', " + checksum("SELECT 1;\n") + ", 'deploy', 10, true)");
    }

    private TestImagesConfiguration configuration(PostgreSQLContainer source, Path reference, Path migrations, Path archive)
    {
        TestImagesConfiguration.Database database = new TestImagesConfiguration.Database("app", "production", null, List.of("currencies"), List.of(), null, List.of(
            new TestImagesConfiguration.DataTable("currencies", null, null, false),
            new TestImagesConfiguration.DataTable("flyway_schema_history", null, null, true)));
        TestImagesConfiguration.Image image = new TestImagesConfiguration.Image("shop", List.of(database), List.of(), List.of(),
            new TestImagesConfiguration.Container("registry.example.com/team/shop-postgres", "postgres:18.7", null, null), null, null,
            new TestImagesConfiguration.Credentials("test", "test", "shop", null), temp.resolve("image").toFile(),
            List.of(new TestImagesConfiguration.RegexReference(reference.toFile(), "^\\s+image: registry\\.example\\.com/team/shop-postgres:(\\S+)$")),
            List.of(new TestImagesConfiguration.ArchiveRule(migrations.toFile(), archive.toFile(), "3 months", null, List.of())));
        return new TestImagesConfiguration(List.of(new TestImagesConfiguration.Jdbc("production", "postgres", source.getJdbcUrl(), source.getUsername(),
            TestImagesConfiguration.Timeouts.DEFAULTS)), List.of(image));
    }

    private static TestImageLog log(List<String> log)
    {
        return new TestImageLog()
        {
            @Override
            public void info(String message)
            {
                log.add("info: " + message);
            }

            @Override
            public void warn(String message)
            {
                log.add("warn: " + message);
            }

            @Override
            public void output(String line)
            {
                log.add("output: " + line);
            }
        };
    }

    private static int checksum(String content)
    {
        try {
            return FlywayChecksum.of(content.getBytes(StandardCharsets.UTF_8));
        } catch (java.nio.charset.CharacterCodingException e) {
            throw new IllegalStateException(e);
        }
    }
}
