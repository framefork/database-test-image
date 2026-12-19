package org.framefork.database.test.image.mysql.testing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TimeZone;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import org.framefork.database.test.image.internal.connection.ConnectionException;
import org.framefork.database.test.image.internal.connection.ConnectionSpec;
import org.framefork.database.test.image.internal.connection.Connections;
import org.framefork.database.test.image.internal.connection.Engine;
import org.framefork.database.test.image.internal.connection.Secret;
import org.framefork.database.test.image.internal.connection.Timeouts;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.testcontainers.mysql.MySQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * Pinned sessions against a MySQL server whose defaults differ from every pinned setting: another time zone, {@code ANSI_QUOTES}, no statement limit, a
 * lock wait of a year, and {@code SHOW CREATE TABLE} without quotes and with every table option.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
abstract class MySqlConnectionSuite
{

    private static final String PASSWORD = "s3cr3t-control";

    private static final Timeouts SHORT = new Timeouts(Duration.ofSeconds(1), Duration.ofSeconds(1), Duration.ofSeconds(1));

    /**
     * So that the lock timeout, not the statement timeout, ends a statement that waits for a lock. {@code max_execution_time} also interrupts a SELECT that
     * waits for a metadata lock, so with equal limits either error may win.
     */
    private static final Timeouts LOCK_SHORTER_THAN_STATEMENT = new Timeouts(Duration.ofSeconds(5), Duration.ofSeconds(1), Duration.ofSeconds(1));

    private MySQLContainer server;

    abstract String image();

    @BeforeAll
    void start() throws SQLException
    {
        server = new MySQLContainer(DockerImageName.parse(image()).asCompatibleSubstituteFor("mysql"));
        server.withTmpFs(Map.of("/var/lib/mysql", "rw"));
        server.withLabel("purpose", "database-test-image-connection-test");
        server.withDatabaseName("shop");
        server.withPassword(PASSWORD);
        server.withCommand("--default-time-zone=+02:00", "--sql-mode=ANSI_QUOTES,PIPES_AS_CONCAT", "--lock-wait-timeout=31536000", "--max-execution-time=0",
            "--show-create-table-verbosity=ON");
        server.start();
        try (Connection root = root(); Statement statement = root.createStatement()) {
            statement.execute("CREATE TABLE shop.orders (id int PRIMARY KEY, created_at timestamp DEFAULT '2024-01-01 12:00:00')");
            statement.execute("INSERT INTO shop.orders (id) VALUES (1)");
            // Not a server option; new sessions take the global value.
            statement.execute("SET GLOBAL sql_quote_show_create = 0");
        }
    }

    @AfterAll
    void stop()
    {
        server.stop();
    }

    @Test
    void pinsEverySettingWhateverTheServerAndTheJvmUse() throws SQLException
    {
        TimeZone jvm = TimeZone.getDefault();
        TimeZone.setDefault(TimeZone.getTimeZone("Pacific/Auckland"));
        try (Connection connection = open(Timeouts.DEFAULTS);
            Statement statement = connection.createStatement();
            ResultSet rs = statement.executeQuery("SELECT @@session.time_zone, @@session.sql_mode, @@session.transaction_read_only, @@session.max_execution_time,"
                + " @@session.lock_wait_timeout, @@session.innodb_lock_wait_timeout, @@session.autocommit, @@session.character_set_client,"
                + " CAST(created_at AS char) FROM shop.orders")) {
            assertThat(rs.next()).isTrue();
            assertThat(rs.getString(1)).isEqualTo("+00:00");
            assertThat(rs.getString(2)).isEqualTo("ONLY_FULL_GROUP_BY,STRICT_TRANS_TABLES,NO_ZERO_IN_DATE,NO_ZERO_DATE,ERROR_FOR_DIVISION_BY_ZERO,NO_ENGINE_SUBSTITUTION");
            assertThat(rs.getInt(3)).isEqualTo(1);
            assertThat(rs.getLong(4)).isEqualTo(15000);
            assertThat(rs.getLong(5)).isEqualTo(10);
            assertThat(rs.getLong(6)).isEqualTo(10);
            assertThat(rs.getInt(7)).isEqualTo(1);
            assertThat(rs.getString(8)).isEqualTo("utf8mb4");
            // The server stored the default at +02:00, so UTC shows it two hours earlier.
            assertThat(rs.getString(9)).isEqualTo("2024-01-01 10:00:00");
            assertThat(connection.getAutoCommit()).isTrue();
            assertThat(connection.isReadOnly()).isTrue();
            try (ResultSet settings = statement.executeQuery("SELECT @@session.sql_quote_show_create, @@session.show_create_table_verbosity")) {
                assertThat(settings.next()).isTrue();
                assertThat(settings.getInt(1)).isEqualTo(1);
                assertThat(settings.getInt(2)).isEqualTo(0);
            }
            try (ResultSet create = statement.executeQuery("SHOW CREATE TABLE shop.orders")) {
                assertThat(create.next()).isTrue();
                assertThat(create.getString(2)).startsWith("CREATE TABLE `orders` (").doesNotContain("ROW_FORMAT");
            }
        } finally {
            TimeZone.setDefault(jvm);
        }
    }

    @Test
    void refusesEveryWrite() throws SQLException
    {
        try (Connection connection = open(Timeouts.DEFAULTS); Statement statement = connection.createStatement()) {
            List<String> writes = List.of(
                "INSERT INTO shop.orders (id) VALUES (2)",
                "UPDATE shop.orders SET id = 3",
                "DELETE FROM shop.orders",
                "CREATE TABLE shop.created (id int)",
                "DROP TABLE shop.orders");
            for (String write : writes) {
                assertThatThrownBy(() -> statement.execute(write)).as(write).isInstanceOf(SQLException.class);
            }
        }
        try (Connection root = root(); Statement statement = root.createStatement(); ResultSet rs = statement.executeQuery("SELECT COUNT(*) FROM shop.orders")) {
            assertThat(rs.next()).isTrue();
            assertThat(rs.getInt(1)).isEqualTo(1);
        }
    }

    @Test
    void aStatementOverTheLimitFailsAndTheConnectionStaysUsable() throws SQLException
    {
        try (Connection connection = open(SHORT); Statement statement = connection.createStatement()) {
            long start = System.nanoTime();
            assertThatThrownBy(() -> statement.executeQuery("SELECT COUNT(*) FROM information_schema.columns a, information_schema.columns b, information_schema.columns c"))
                .isInstanceOf(SQLException.class)
                .hasMessageContaining("maximum statement execution time exceeded");
            assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(10));
            try (ResultSet rs = statement.executeQuery("SELECT 1")) {
                assertThat(rs.next()).isTrue();
            }
        }
    }

    @Test
    void aLockHeldByAnotherSessionFailsAfterTheLockTimeout() throws SQLException
    {
        try (Connection holder = root(); Statement lock = holder.createStatement(); Connection connection = open(LOCK_SHORTER_THAN_STATEMENT);
            Statement statement = connection.createStatement()) {
            lock.execute("LOCK TABLES shop.orders WRITE");
            long start = System.nanoTime();
            assertThatThrownBy(() -> statement.executeQuery("SELECT * FROM shop.orders"))
                .isInstanceOf(SQLException.class)
                .hasMessageContaining("Lock wait timeout exceeded");
            assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(4));
            lock.execute("UNLOCK TABLES");
        }
    }

    @Test
    void aServerThatNeverAnswersFailsAfterTheConnectTimeout() throws IOException
    {
        List<Socket> accepted = new ArrayList<>();
        try (ServerSocket silent = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            Thread acceptor = Thread.ofVirtual().start(() -> {
                try {
                    accepted.add(silent.accept());
                } catch (IOException e) {
                    // The socket closed at the end of the test.
                }
            });
            ConnectionSpec spec = new ConnectionSpec.Jdbc("silent", Engine.MYSQL, "jdbc:mysql://127.0.0.1:" + silent.getLocalPort() + "/shop", "root", new Secret(PASSWORD), SHORT);
            long start = System.nanoTime();
            assertThatThrownBy(() -> Connections.open(spec, getClass().getClassLoader()))
                .isInstanceOf(ConnectionException.class)
                .hasMessageStartingWith("Connection silent: cannot connect: ")
                .hasMessageNotContaining(PASSWORD);
            assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(10));
            acceptor.interrupt();
        } finally {
            for (Socket socket : accepted) {
                socket.close();
            }
        }
    }

    @Test
    void aServerThatStopsAnsweringMidQueryFailsWithinTheNetworkTimeout() throws Exception
    {
        // The statement limit is longer than the query, so only the network timeout of four seconds can end the wait.
        Timeouts timeouts = new Timeouts(Duration.ofSeconds(3), Duration.ofSeconds(1), Duration.ofSeconds(1));
        try (Connection connection = open(timeouts); Statement statement = connection.createStatement()) {
            long start = System.nanoTime();
            CompletableFuture<Void> query = CompletableFuture.runAsync(() -> {
                try (ResultSet rs = statement.executeQuery("SELECT SLEEP(2)")) {
                    rs.next();
                } catch (SQLException e) {
                    throw new CompletionException(e);
                }
            });
            Thread.sleep(500);
            server.getDockerClient().pauseContainerCmd(server.getContainerId()).exec();
            try {
                assertThatThrownBy(() -> query.get(30, TimeUnit.SECONDS))
                    .isInstanceOf(ExecutionException.class)
                    .cause().isInstanceOf(SQLException.class);
                assertThat(Duration.ofNanos(System.nanoTime() - start)).isBetween(Duration.ofSeconds(3), Duration.ofSeconds(15));
            } finally {
                server.getDockerClient().unpauseContainerCmd(server.getContainerId()).exec();
            }
        }
    }

    @Test
    void aDriverMessageNeverShowsTheUrlQuery()
    {
        ConnectionSpec spec = new ConnectionSpec.Jdbc("shop", Engine.MYSQL, "jdbc:mysql://127.0.0.1:99999999/shop?marker=url-query-control", "root",
            new Secret(PASSWORD), SHORT);

        assertThatThrownBy(() -> Connections.open(spec, getClass().getClassLoader()))
            .isInstanceOf(ConnectionException.class)
            .satisfies(e -> assertThat(stackTrace(e)).doesNotContain("url-query-control").doesNotContain(PASSWORD));
    }

    @Test
    void aParserMessageThatQuotesTheRestOfTheUrlNeverShowsIt()
    {
        String url = server.getJdbcUrl() + (server.getJdbcUrl().contains("?") ? "&" : "?") + "x+=1&marker=url-query-control";
        ConnectionSpec spec = new ConnectionSpec.Jdbc("shop", Engine.MYSQL, url, "root", new Secret(PASSWORD), SHORT);

        assertThatThrownBy(() -> Connections.open(spec, getClass().getClassLoader()))
            .isInstanceOf(ConnectionException.class)
            .hasMessageContaining("near '****'")
            .satisfies(e -> assertThat(stackTrace(e)).doesNotContain("url-query-control").doesNotContain(PASSWORD))
            .cause().isInstanceOf(SQLException.class);
    }

    @Test
    void aWrongPasswordIsNotInTheMessage()
    {
        ConnectionSpec spec = new ConnectionSpec.Jdbc("shop", Engine.MYSQL, server.getJdbcUrl(), "root", new Secret(PASSWORD + "-wrong"), Timeouts.DEFAULTS);

        assertThatThrownBy(() -> Connections.open(spec, getClass().getClassLoader()))
            .isInstanceOf(ConnectionException.class)
            .hasMessageContaining("Access denied")
            .hasMessageNotContaining(PASSWORD);
    }

    private static String stackTrace(Throwable e)
    {
        StringWriter text = new StringWriter();
        e.printStackTrace(new PrintWriter(text));
        return text.toString();
    }

    private Connection open(Timeouts timeouts)
    {
        return Connections.open(new ConnectionSpec.Jdbc("shop", Engine.MYSQL, server.getJdbcUrl(), "root", new Secret(PASSWORD), timeouts), getClass().getClassLoader());
    }

    private Connection root() throws SQLException
    {
        return DriverManager.getConnection(server.getJdbcUrl(), "root", PASSWORD);
    }
}
