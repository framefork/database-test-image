package org.framefork.database.test.image.mysql.testing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.stream.Stream;
import org.framefork.database.test.image.ArchivedMigration;
import org.framefork.database.test.image.BuildResult;
import org.framefork.database.test.image.DatabaseTestImages;
import org.framefork.database.test.image.RunOptions;
import org.framefork.database.test.image.TestImageException;
import org.framefork.database.test.image.TestImageLog;
import org.framefork.database.test.image.TestImagesConfiguration;
import org.framefork.database.test.image.internal.archive.FlywayChecksum;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.io.TempDir;
import org.testcontainers.mysql.MySQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * The whole build through the public API against an invented production server, with a {@code docker} program that records its calls. A failure at each
 * stage must leave the reference file and the migrations as they were.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class MySqlFlowTest
{

    private static final String ROOT_PASSWORD = "source-root";

    private static final Instant NOW = Instant.parse("2026-12-18T10:00:00Z");

    private static final Map<String, String> MIGRATIONS = Map.of(
        "V202401010000__orders.sql", "CREATE TABLE orders (id int PRIMARY KEY);\n",
        "V202402010000__currencies.sql", "CREATE TABLE currencies (code char(3) PRIMARY KEY);\n",
        "V202403010000__no_pk.sql", "CREATE TABLE no_pk (a int);\n");

    private MySQLContainer source;

    @TempDir
    Path temp;

    private Path reference;

    private Path migrations;

    private Path archive;

    private Path calls;

    private final List<String> log = new ArrayList<>();

    /** Runs when the log receives an info line, so a test can change production between two stages of a build. */
    private Consumer<String> onInfo = message -> { };

    @BeforeAll
    void start() throws SQLException
    {
        source = new MySQLContainer(DockerImageName.parse("mysql:8.4.10").asCompatibleSubstituteFor("mysql"));
        source.withTmpFs(Map.of("/var/lib/mysql", "rw"));
        source.withLabel("purpose", "database-test-image-flow-test");
        source.withDatabaseName("shop");
        source.withPassword(ROOT_PASSWORD);
        source.start();
        try (Connection root = DriverManager.getConnection(source.getJdbcUrl(), "root", ROOT_PASSWORD); Statement statement = root.createStatement()) {
            statement.execute("CREATE TABLE shop.orders (id int PRIMARY KEY)");
            statement.execute("CREATE TABLE shop.currencies (code char(3) PRIMARY KEY)");
            statement.execute("INSERT INTO shop.currencies VALUES ('CZK'), ('EUR')");
            statement.execute("CREATE TABLE shop.no_pk (a int)");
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
        }
    }

    @AfterAll
    void stop()
    {
        source.close();
    }

    @BeforeEach
    void project() throws IOException
    {
        reference = Files.writeString(temp.resolve("IntegrationTestBase.java"), "class IntegrationTestBase { static final String MYSQL_IMAGE_TAG = \"old\"; }\n");
        migrations = Files.createDirectories(temp.resolve("db/migration"));
        for (Map.Entry<String, String> migration : MIGRATIONS.entrySet()) {
            Files.writeString(migrations.resolve(migration.getKey()), migration.getValue());
        }
        archive = temp.resolve("db/archive");
        calls = temp.resolve("docker-calls.txt");
    }

    @Test
    void aBuildWritesTheTagAndMovesTheAppliedMigrationsLast() throws Exception
    {
        BuildResult result = DatabaseTestImages.build(configuration(List.of("orders", "currencies"), List.of("currencies")), "shop", false, options(Map.of()));

        assertThat(result.reused()).isFalse();
        assertThat(result.tag()).matches("202612181000-[0-9a-f]{12}");
        assertThat(result.image()).isEqualTo("registry.example.com/team/shop-mysql:" + result.tag());
        assertThat(Files.readString(reference)).contains("MYSQL_IMAGE_TAG = \"" + result.tag() + "\"");
        assertThat(result.updatedReferences()).containsExactly(reference.toFile());
        assertThat(result.archivedMigrations()).containsExactly(
            new ArchivedMigration(migrations.resolve("V202401010000__orders.sql").toFile(), archive.resolve("V202401010000__orders.sql").toFile()),
            new ArchivedMigration(migrations.resolve("V202402010000__currencies.sql").toFile(), archive.resolve("V202402010000__currencies.sql").toFile()));
        assertThat(migrations.toFile().list()).containsExactly("V202403010000__no_pk.sql");
        assertThat(Files.readString(temp.resolve("image/init.d/20-data.sql"))).contains("'CZK'").contains("V202401010000__orders.sql");
        assertThat(dockerCalls()).containsExactly(
            "image ls --format {{.Tag}} registry.example.com/team/shop-mysql",
            "version --format {{.Server.Os}}/{{.Server.Arch}}",
            "buildx build --progress=plain --provenance=false --platform linux/amd64 --load --tag " + result.image() + " " + temp.resolve("image"));
        assertThat(log).contains("info: Image: " + result.image(), "info: Updated " + reference, "output: built");
        assertThat(log).filteredOn(line -> line.contains(ROOT_PASSWORD)).isEmpty();
    }

    @Test
    void aBuildReusesTheTagOfAnImageWithTheSameContent() throws Exception
    {
        TestImagesConfiguration configuration = configuration(List.of("orders", "currencies"), List.of("currencies"));
        BuildResult first = DatabaseTestImages.build(configuration, "shop", false, options(Map.of()));
        try (Stream<Path> moved = Files.list(archive)) {
            for (Path file : moved.toList()) {
                Files.delete(file);
            }
        }
        Files.delete(archive);
        project();
        Files.delete(calls);

        BuildResult second = DatabaseTestImages.build(configuration, "shop", false,
            options(Map.of("FAKE_LS_OUTPUT", String.join("\n", List.of("latest", "209901010000-" + first.tag().substring(13), first.tag())))).withClock(Clock.fixed(NOW.plusSeconds(3600), ZoneOffset.UTC)));

        assertThat(second.reused()).isTrue();
        assertThat(second.tag()).isEqualTo(first.tag());
        assertThat(dockerCalls()).containsExactly("image ls --format {{.Tag}} registry.example.com/team/shop-mysql");
        assertThat(Files.readString(reference)).contains("MYSQL_IMAGE_TAG = \"" + first.tag() + "\"");
    }

    @Test
    void aSchemaFailureChangesNothing() throws Exception
    {
        assertUntouchedAfter(configuration(List.of("orders", "no_such_table"), List.of()), Map.of(),
            "Pattern 'no_such_table' matches no table or view in production.shop");
        assertThat(temp.resolve("image")).doesNotExist();
    }

    @Test
    void aDataFailureChangesNothing() throws Exception
    {
        assertUntouchedAfter(configuration(List.of("orders", "no_pk"), List.of("no_pk")), Map.of(),
            "production.shop: the data table no_pk has no primary key, which orders its rows so that the same data always gives the same image");
        assertThat(temp.resolve("image")).doesNotExist();
    }

    @Test
    void anEditedMigrationFailsBeforeTheSchemaIsRead() throws Exception
    {
        Files.writeString(migrations.resolve("V202401010000__orders.sql"), "CREATE TABLE orders (id bigint PRIMARY KEY);\n");
        assertUntouchedAfter(configuration(List.of("orders", "no_such_table"), List.of()), Map.of(), "V202401010000__orders.sql");
        assertThat(temp.resolve("image")).doesNotExist();
    }

    @Test
    void aFailedImageBuildChangesNothing() throws Exception
    {
        assertUntouchedAfter(configuration(List.of("orders", "currencies"), List.of("currencies")), Map.of("FAKE_BUILD_EXIT", "1"), "failed with exit code 1");
        assertThat(dockerCalls()).hasSize(3);
    }

    /** The image and the references stay when the moves fail, so the message must say that only the moves were undone. */
    @Test
    void anArchiveFailureAfterTheReferencesSaysWhatStays() throws Exception
    {
        // A file where the archive folder goes, created while the image builds, after the archive was planned.
        Map<String, String> docker = Map.of("FAKE_BUILD_HOOK", "touch '" + archive + "'");
        assertThatThrownBy(() -> DatabaseTestImages.build(configuration(List.of("orders", "currencies"), List.of("currencies")), "shop", false, options(docker)))
            .isInstanceOf(TestImageException.class)
            .hasMessageMatching("(?s)The image registry\\.example\\.com/team/shop-mysql:202612181000-[0-9a-f]{12} exists and the references hold its tag; moving the"
                + " migrations failed:\n.+");

        assertThat(Files.readString(reference)).doesNotContain("\"old\"");
        assertThat(migrations.toFile().list()).containsExactlyInAnyOrderElementsOf(MIGRATIONS.keySet());
        assertThat(archive).isRegularFile();
    }

    /** A deploy between the schema and the rows would give an image whose history holds a migration that its schema lacks. */
    @Test
    void aMigrationDuringTheBuildFailsIt() throws Exception
    {
        onInfo = message -> {
            if (message.endsWith(" tables, 0 views")) {
                execute("INSERT INTO shop.flyway_schema_history (installed_rank, version, description, type, script, checksum, installed_by, execution_time, success)"
                    + " VALUES (99, '202412010000', 'm', 'SQL', 'V202412010000__deploy.sql', 1, 'deploy', 10, 1)");
            }
        };
        try {
            assertUntouchedAfter(configuration(List.of("orders", "currencies"), List.of("currencies")), Map.of(),
                "Production migrated during the build: the history production.shop.flyway_schema_history changed while the schema and the rows were read;"
                    + " run the build again");
            assertThat(dockerCalls()).isEmpty();
        } finally {
            onInfo = message -> { };
            execute("DELETE FROM shop.flyway_schema_history WHERE installed_rank = 99");
        }
    }

    private void execute(String sql)
    {
        try (Connection root = DriverManager.getConnection(source.getJdbcUrl(), "root", ROOT_PASSWORD); Statement statement = root.createStatement()) {
            statement.execute(sql);
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    void anArchiveRunBuildsNothing() throws Exception
    {
        List<ArchivedMigration> moved = DatabaseTestImages.archive(configuration(List.of("orders", "no_such_table"), List.of()), "shop", options(Map.of()));

        assertThat(moved).extracting(migration -> migration.to().getName()).containsExactly("V202401010000__orders.sql", "V202402010000__currencies.sql");
        assertThat(archive.toFile().list()).containsExactlyInAnyOrder("V202401010000__orders.sql", "V202402010000__currencies.sql");
        assertThat(dockerCalls()).isEmpty();
        assertThat(temp.resolve("image")).doesNotExist();
        assertThat(Files.readString(reference)).contains("\"old\"");
    }

    @Test
    void aWrongPasswordFailsWithoutTheReferences() throws Exception
    {
        assertThatThrownBy(() -> DatabaseTestImages.build(configuration(List.of("orders"), List.of()), "shop", false,
            RunOptions.of(Map.of("production", "wrong-password"), log()).withDocker(docker(Map.of())).withClock(Clock.fixed(NOW, ZoneOffset.UTC))))
            .isInstanceOf(TestImageException.class)
            .hasMessageStartingWith("Connection production: cannot connect: Access denied")
            .hasMessageNotContaining("wrong-password");
        assertThat(Files.readString(reference)).contains("\"old\"");
    }

    private void assertUntouchedAfter(TestImagesConfiguration configuration, Map<String, String> docker, String message) throws IOException
    {
        String referenceBefore = Files.readString(reference);
        assertThatThrownBy(() -> DatabaseTestImages.build(configuration, "shop", false, options(docker)))
            .isInstanceOf(TestImageException.class)
            .hasMessageContaining(message);
        assertThat(Files.readString(reference)).isEqualTo(referenceBefore);
        assertThat(migrations.toFile().list()).containsExactlyInAnyOrderElementsOf(MIGRATIONS.keySet());
        assertThat(archive).doesNotExist();
    }

    private TestImagesConfiguration configuration(List<String> include, List<String> data)
    {
        List<TestImagesConfiguration.DataTable> tables = new ArrayList<>();
        data.forEach(table -> tables.add(new TestImagesConfiguration.DataTable(table, null, null, false)));
        tables.add(new TestImagesConfiguration.DataTable("flyway_schema_history", null, null, true));
        TestImagesConfiguration.Database database = new TestImagesConfiguration.Database("shop", "production", null, include, List.of(), null, tables);
        TestImagesConfiguration.Image image = new TestImagesConfiguration.Image("shop", List.of(database), List.of(), List.of(),
            new TestImagesConfiguration.Container("registry.example.com/team/shop-mysql", "mysql:8.4.10", null, null), null, null,
            new TestImagesConfiguration.Credentials("test", "test", "shop", null), temp.resolve("image").toFile(),
            List.of(new TestImagesConfiguration.ConstantReference(reference.toFile(), "MYSQL_IMAGE_TAG")),
            List.of(new TestImagesConfiguration.ArchiveRule(migrations.toFile(), archive.toFile(), "1 month", null, List.of())));
        TestImagesConfiguration.Jdbc connection = new TestImagesConfiguration.Jdbc("production", "mysql", source.getJdbcUrl(), "root",
            TestImagesConfiguration.Timeouts.DEFAULTS);
        return new TestImagesConfiguration(List.of(connection), List.of(image));
    }

    private RunOptions options(Map<String, String> docker) throws IOException
    {
        return RunOptions.of(Map.of("production", ROOT_PASSWORD), log()).withDocker(docker(docker)).withClock(Clock.fixed(NOW, ZoneOffset.UTC));
    }

    // A docker program that records its calls and answers as the environment tells it: FAKE_LS_OUTPUT for image ls, FAKE_BUILD_EXIT for buildx build, which
    // first runs the shell command FAKE_BUILD_HOOK.
    private RunOptions.Docker docker(Map<String, String> settings) throws IOException
    {
        Path executable = temp.resolve("docker");
        Files.writeString(executable, """
            #!/bin/sh
            echo "$*" >> '%s'
            case "$1 $2" in
                "image ls") printf '%%s' "${FAKE_LS_OUTPUT:-}"; exit 0 ;;
                "version --format") echo "linux/amd64"; exit 0 ;;
                "buildx build") sh -c "${FAKE_BUILD_HOOK:-true}"; echo built; exit "${FAKE_BUILD_EXIT:-0}" ;;
            esac
            echo "unexpected call: $*"
            exit 99
            """.formatted(calls), StandardCharsets.UTF_8);
        Files.setPosixFilePermissions(executable, PosixFilePermissions.fromString("rwxr-xr-x"));
        Map<String, String> environment = new HashMap<>(settings);
        environment.put("PATH", "/usr/bin:/bin");
        return new RunOptions.Docker(executable.toString(), environment);
    }

    private TestImageLog log()
    {
        return new TestImageLog()
        {
            @Override
            public void info(String message)
            {
                log.add("info: " + message);
                onInfo.accept(message);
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

    private List<String> dockerCalls() throws IOException
    {
        if (!Files.exists(calls)) {
            return List.of();
        }
        try (Stream<String> lines = Files.lines(calls)) {
            return lines.toList();
        }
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
