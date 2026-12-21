package org.framefork.database.test.image.mysql.testing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import org.framefork.database.test.image.internal.connection.Engine;
import org.framefork.database.test.image.internal.image.BakeMode;
import org.framefork.database.test.image.internal.image.ContentHash;
import org.framefork.database.test.image.internal.image.GeneratedScripts;
import org.framefork.database.test.image.internal.image.ImageCredentials;
import org.framefork.database.test.image.internal.image.ImageException;
import org.framefork.database.test.image.internal.image.ImageSpec;
import org.framefork.database.test.image.internal.image.LocalImageBuild;
import org.framefork.database.test.image.internal.image.WorkingDirectory;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.testcontainers.containers.Container;
import org.testcontainers.mysql.MySQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * Builds images with {@code --load} from hand-written init scripts, starts them, and checks the schema, the rows, the order of the scripts and the
 * credentials. The {@code after} file has no {@code SET NAMES} and holds a raw CR LF, which only the client config keeps.
 */
abstract class MySqlImageBuildSuite
{

    private static final String SCHEMA = """
        CREATE TABLE shop.items (id int AUTO_INCREMENT PRIMARY KEY, name varchar(100) NOT NULL);
        CREATE TABLE shop.audit (n int NOT NULL);
        """;

    private static final String DATA = "SET NAMES utf8mb4;\nINSERT INTO shop.items VALUES (1, 'Příliš žluťoučký kůň'), (2, 'x\\r\\ny');\n";

    private static final String TRIGGERS = "CREATE TRIGGER shop.items_ai AFTER INSERT ON shop.items FOR EACH ROW INSERT INTO shop.audit VALUES (NEW.id);\n";

    @TempDir
    Path temp;

    private final List<String> images = new ArrayList<>();

    abstract String image();

    @AfterEach
    void removeImages() throws IOException, InterruptedException
    {
        for (String image : images) {
            new ProcessBuilder("docker", "image", "rm", "--force", image).redirectErrorStream(true).start().waitFor();
        }
    }

    @Test
    void aDataDirImageStartsReadyOnTmpfsAndKeepsDataOverARestart() throws Exception
    {
        String image = build(BakeMode.DATA_DIR, image(), null, SCHEMA);

        try (MySQLContainer container = start(image, true)) {
            assertTheImageHoldsTheDatabase(container);
            assertThat(container.getLogs()).doesNotContain("/docker-entrypoint-initdb.d/");
        }
        try (MySQLContainer container = start(image, false)) {
            query(container, "INSERT INTO shop.items (name) VALUES ('kept')");
            container.getDockerClient().restartContainerCmd(container.getContainerId()).exec();
            assertThat(query(container, "SELECT name FROM shop.items WHERE id = 4")).isEqualTo("kept");
        }
    }

    @Test
    void anInitScriptsImageRunsTheScriptsAtStart() throws Exception
    {
        String image = build(BakeMode.INIT_SCRIPTS, image(), null, SCHEMA);

        try (MySQLContainer container = start(image, true)) {
            assertTheImageHoldsTheDatabase(container);
        }
    }

    @Test
    void aCustomDockerfileIsTheBase() throws Exception
    {
        Path dockerfile = Files.writeString(temp.resolve("Dockerfile.base"), "FROM " + image() + "\nRUN echo custom > /custom.txt\n");
        String image = build(BakeMode.DATA_DIR, null, dockerfile, SCHEMA);

        try (MySQLContainer container = start(image, true)) {
            assertTheImageHoldsTheDatabase(container);
            assertThat(container.execInContainer("cat", "/custom.txt").getStdout()).isEqualTo("custom\n");
        }
    }

    @Test
    void aBrokenInitScriptFailsTheBuildWithTheSqlError()
    {
        assertThatThrownBy(() -> build(BakeMode.DATA_DIR, image(), null, "CREATE TABLE shop.broken (;\n"))
            .isInstanceOf(ImageException.class)
            .hasMessageContaining("failed with exit code 1")
            .hasMessageContaining("ERROR 1064 (42000) at line 1")
            .hasMessageContaining("a script in the init.d directory probably failed, read the build output printed before this message");
    }

    private void assertTheImageHoldsTheDatabase(MySQLContainer container) throws SQLException
    {
        try (Connection test = DriverManager.getConnection(container.getJdbcUrl(), "test", "test"); Statement statement = test.createStatement()) {
            assertThat(rows(statement, "SELECT CONCAT(id, ':', HEX(name)) FROM shop.items ORDER BY id")).containsExactly(
                "1:" + hex("Příliš žluťoučký kůň"),
                "2:" + hex("x\r\ny"),
                "3:" + hex("čaj\r\nraw"));
            assertThat(rows(statement, "SELECT n FROM shop.audit")).as("the triggers load after the rows and before the after files").containsExactly("3");
            assertThat(rows(statement, "SELECT COUNT(*) FROM shop.created_before")).containsExactly("0");
            statement.execute("INSERT INTO shop.items (name) VALUES ('new')");
            assertThat(rows(statement, "SELECT n FROM shop.audit ORDER BY n")).containsExactly("3", "4");
        }
        try (Connection root = DriverManager.getConnection(container.getJdbcUrl(), "root", "test")) {
            assertThat(root.isValid(1)).isTrue();
        }
    }

    private String build(BakeMode bake, @Nullable String base, @Nullable Path dockerfile, String schema) throws IOException
    {
        Path before = Files.writeString(temp.resolve("create_before.sql"), "CREATE TABLE shop.created_before (id int PRIMARY KEY);\n");
        // No SET NAMES and a raw CR LF: the client config of the image must read the file as utf8mb4 in binary mode.
        Path after = Files.writeString(temp.resolve("after.sql"), "INSERT INTO shop.items VALUES (3, 'čaj\r\nraw');\n", StandardCharsets.UTF_8);
        ImageSpec spec = new ImageSpec(Engine.MYSQL, base, dockerfile, List.of("linux/amd64", "linux/arm64"), bake, new ImageCredentials("test", "test", "shop", null),
            List.of(before), List.of(after));
        Path directory = temp.resolve("image");
        WorkingDirectory.write(directory, spec, new GeneratedScripts(schema, DATA, TRIGGERS));
        String image = "database-test-image-test/" + image().replaceAll("[^a-z0-9]+", "-") + "-" + bake.configValue() + ":"
            + ContentHash.tag(Instant.now(), ContentHash.of(directory, spec));
        images.add(image);
        LocalImageBuild.build(directory, image, line -> {
        });
        return image;
    }

    private MySQLContainer start(String image, boolean tmpfs)
    {
        MySQLContainer container = new MySQLContainer(DockerImageName.parse(image).asCompatibleSubstituteFor("mysql"));
        if (tmpfs) {
            container.withTmpFs(Map.of("/var/lib/mysql", "rw"));
        }
        container.withLabel("purpose", "database-test-image-build-test");
        container.withDatabaseName("shop");
        container.withUsername("test");
        container.withPassword("test");
        container.start();
        return container;
    }

    /** One value through the client inside the container, which still answers after a restart that moved the mapped port; retried until the server is up. */
    private static String query(MySQLContainer container, String sql) throws Exception
    {
        Instant deadline = Instant.now().plus(Duration.ofSeconds(60));
        while (true) {
            Container.ExecResult result = container.execInContainer("mysql", "--user=test", "--password=test", "--batch", "--skip-column-names", "shop", "--execute", sql);
            if (result.getExitCode() == 0) {
                return result.getStdout().strip();
            }
            if (Instant.now().isAfter(deadline)) {
                throw new AssertionError("The query failed: " + result.getStderr());
            }
            Thread.sleep(500);
        }
    }

    private static List<String> rows(Statement statement, String sql) throws SQLException
    {
        List<String> rows = new ArrayList<>();
        try (ResultSet rs = statement.executeQuery(sql)) {
            while (rs.next()) {
                rows.add(rs.getString(1));
            }
        }
        return rows;
    }

    private static String hex(String text)
    {
        return HexFormat.of().withUpperCase().formatHex(text.getBytes(StandardCharsets.UTF_8));
    }
}
