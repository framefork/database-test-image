package org.framefork.database.test.image.postgres.testing;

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
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/** Pinned sessions against a PostgreSQL server whose defaults differ from every pinned setting. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
abstract class PostgresConnectionSuite
{

    private static final String PASSWORD = "s3cr3t-control";

    private static final Timeouts SHORT = new Timeouts(Duration.ofSeconds(1), Duration.ofSeconds(1), Duration.ofSeconds(1));

    /** So that the lock timeout, not the statement timeout, ends a statement that waits for a lock. */
    private static final Timeouts LOCK_SHORTER_THAN_STATEMENT = new Timeouts(Duration.ofSeconds(5), Duration.ofSeconds(1), Duration.ofSeconds(1));

    private PostgreSQLContainer server;

    abstract String image();

    @BeforeAll
    void start() throws SQLException
    {
        server = new PostgreSQLContainer(DockerImageName.parse(image()).asCompatibleSubstituteFor("postgres"));
        server.setWaitStrategy(Wait.forSuccessfulCommand("pg_isready --host=127.0.0.1"));
        server.withTmpFs(Map.of("/var/lib/postgresql", "rw"));
        server.withLabel("purpose", "database-test-image-connection-test");
        server.withDatabaseName("shop");
        server.withPassword(PASSWORD);
        server.withCommand("postgres", "-c", "fsync=off", "-c", "TimeZone=Asia/Tokyo", "-c", "search_path=elsewhere", "-c", "quote_all_identifiers=on",
            "-c", "DateStyle=SQL, DMY", "-c", "IntervalStyle=sql_standard", "-c", "extra_float_digits=0", "-c", "bytea_output=escape",
            "-c", "statement_timeout=0", "-c", "lock_timeout=0");
        server.start();
        try (Connection owner = owner(); Statement statement = owner.createStatement()) {
            statement.execute("CREATE TABLE public.orders (id int PRIMARY KEY)");
            statement.execute("INSERT INTO public.orders VALUES (1)");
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
        TimeZone.setDefault(TimeZone.getTimeZone("Asia/Kolkata"));
        try (Connection connection = open(Timeouts.DEFAULTS); Statement statement = connection.createStatement()) {
            Map<String, String> expected = Map.ofEntries(
                Map.entry("default_transaction_read_only", "on"),
                Map.entry("transaction_read_only", "on"),
                Map.entry("statement_timeout", "15s"),
                Map.entry("lock_timeout", "10s"),
                Map.entry("TimeZone", "UTC"),
                // set_config with an empty text gives an empty path; SET search_path = '' would give one schema with an empty name.
                Map.entry("search_path", ""),
                Map.entry("quote_all_identifiers", "off"),
                Map.entry("standard_conforming_strings", "on"),
                Map.entry("DateStyle", "ISO, MDY"),
                Map.entry("IntervalStyle", "postgres"),
                Map.entry("extra_float_digits", "3"),
                Map.entry("bytea_output", "hex"));
            for (Map.Entry<String, String> setting : expected.entrySet()) {
                try (ResultSet rs = statement.executeQuery("SELECT current_setting('" + setting.getKey() + "')")) {
                    assertThat(rs.next()).isTrue();
                    assertThat(rs.getString(1)).as(setting.getKey()).isEqualTo(setting.getValue());
                }
            }
            try (ResultSet rs = statement.executeQuery("SELECT '2024-01-01 12:00:00+00'::timestamptz::text, current_schemas(false)::text")) {
                assertThat(rs.next()).isTrue();
                assertThat(rs.getString(1)).isEqualTo("2024-01-01 12:00:00+00");
                assertThat(rs.getString(2)).isEqualTo("{}");
            }
            assertThat(connection.getAutoCommit()).isTrue();
        } finally {
            TimeZone.setDefault(jvm);
        }
    }

    @Test
    void refusesEveryWrite() throws SQLException
    {
        try (Connection connection = open(Timeouts.DEFAULTS); Statement statement = connection.createStatement()) {
            List<String> writes = List.of(
                "INSERT INTO public.orders VALUES (2)",
                "UPDATE public.orders SET id = 3",
                "DELETE FROM public.orders",
                "CREATE TABLE public.created (id int)",
                "DROP TABLE public.orders");
            for (String write : writes) {
                assertThatThrownBy(() -> statement.execute(write)).as(write).isInstanceOf(SQLException.class);
            }
            assertThatThrownBy(() -> statement.execute("INSERT INTO public.orders VALUES (4)")).hasMessageContaining("read-only transaction");
        }
        try (Connection owner = owner(); Statement statement = owner.createStatement(); ResultSet rs = statement.executeQuery("SELECT COUNT(*) FROM public.orders")) {
            assertThat(rs.next()).isTrue();
            assertThat(rs.getInt(1)).isEqualTo(1);
        }
    }

    @Test
    void aStatementOverTheLimitFailsAndTheConnectionStaysUsable() throws SQLException
    {
        try (Connection connection = open(SHORT); Statement statement = connection.createStatement()) {
            long start = System.nanoTime();
            assertThatThrownBy(() -> statement.executeQuery("SELECT pg_catalog.pg_sleep(5)"))
                .isInstanceOf(SQLException.class)
                .hasMessageContaining("statement timeout");
            assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(4));
            try (ResultSet rs = statement.executeQuery("SELECT 1")) {
                assertThat(rs.next()).isTrue();
            }
        }
    }

    @Test
    void aLockHeldByAnotherSessionFailsAfterTheLockTimeout() throws SQLException
    {
        try (Connection holder = owner(); Statement lock = holder.createStatement(); Connection connection = open(LOCK_SHORTER_THAN_STATEMENT);
            Statement statement = connection.createStatement()) {
            holder.setAutoCommit(false);
            lock.execute("LOCK TABLE public.orders IN ACCESS EXCLUSIVE MODE");
            long start = System.nanoTime();
            assertThatThrownBy(() -> statement.executeQuery("SELECT * FROM public.orders"))
                .isInstanceOf(SQLException.class)
                .hasMessageContaining("lock timeout");
            assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(4));
            holder.rollback();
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
            ConnectionSpec spec = new ConnectionSpec.Jdbc("silent", Engine.POSTGRESQL, "jdbc:postgresql://127.0.0.1:" + silent.getLocalPort() + "/shop", "test",
                new Secret(PASSWORD), SHORT);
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
                try (ResultSet rs = statement.executeQuery("SELECT pg_catalog.pg_sleep(2)")) {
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
        ConnectionSpec spec = new ConnectionSpec.Jdbc("shop", Engine.POSTGRESQL, "jdbc:postgresql://127.0.0.1:99999999/shop?marker=url-query-control", "test",
            new Secret(PASSWORD), SHORT);

        assertThatThrownBy(() -> Connections.open(spec, getClass().getClassLoader()))
            .isInstanceOf(ConnectionException.class)
            // PostgreSQL's driver quotes the URL when it cannot parse it.
            .hasMessageContaining("jdbc:postgresql://127.0.0.1:99999999/shop?****")
            .satisfies(e -> assertThat(stackTrace(e)).doesNotContain("url-query-control").doesNotContain(PASSWORD));
    }

    @Test
    void aWrongPasswordIsNotInTheMessage()
    {
        ConnectionSpec spec = new ConnectionSpec.Jdbc("shop", Engine.POSTGRESQL, server.getJdbcUrl(), server.getUsername(), new Secret(PASSWORD + "-wrong"),
            Timeouts.DEFAULTS);

        assertThatThrownBy(() -> Connections.open(spec, getClass().getClassLoader()))
            .isInstanceOf(ConnectionException.class)
            .hasMessageContaining("password authentication failed")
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
        return Connections.open(new ConnectionSpec.Jdbc("shop", Engine.POSTGRESQL, server.getJdbcUrl(), server.getUsername(), new Secret(PASSWORD), timeouts),
            getClass().getClassLoader());
    }

    /** The owner of the database, outside the pinned session. */
    private Connection owner() throws SQLException
    {
        return DriverManager.getConnection(server.getJdbcUrl(), server.getUsername(), PASSWORD);
    }
}
