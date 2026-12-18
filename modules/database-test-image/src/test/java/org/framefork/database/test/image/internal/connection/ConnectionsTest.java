package org.framefork.database.test.image.internal.connection;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URL;
import java.net.URLClassLoader;
import java.sql.SQLException;
import java.sql.SQLNonTransientConnectionException;
import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class ConnectionsTest
{

    private static final ClassLoader WITHOUT_DRIVERS = new URLClassLoader(new URL[0], null);

    @Test
    void namesTheMissingDriverAndItsArtifact()
    {
        ConnectionSpec spec = new ConnectionSpec.Jdbc("shop", Engine.MYSQL, "jdbc:mysql://localhost/shop", "reader", new Secret("s3cr3t-control"), Timeouts.DEFAULTS);

        assertThatThrownBy(() -> Connections.open(spec, WITHOUT_DRIVERS))
            .isInstanceOf(ConnectionException.class)
            .hasMessage("Connection shop: the MySQL JDBC driver com.mysql.cj.jdbc.Driver is not on the class path; add com.mysql:mysql-connector-j");
    }

    @Test
    void refusesAUrlOfTheOtherEngine()
    {
        ConnectionSpec spec = new ConnectionSpec.Jdbc("billing", Engine.POSTGRESQL, "jdbc:mysql://localhost/shop", "reader", null, Timeouts.DEFAULTS);

        assertThatThrownBy(() -> Connections.open(spec, WITHOUT_DRIVERS))
            .isInstanceOf(ConnectionException.class)
            .hasMessage("Connection billing: a PostgreSQL connection needs a URL that starts with jdbc:postgresql:");
    }

    @Test
    void checksCloudSqlSettingsBeforeLoadingTheDriver()
    {
        ConnectionSpec spec = new ConnectionSpec.CloudSql("billing", Engine.POSTGRESQL, "p:r:i", "reader", null, null, null, new Secret("s3cr3t-control"), null,
            Timeouts.DEFAULTS);

        assertThatThrownBy(() -> Connections.open(spec, WITHOUT_DRIVERS))
            .isInstanceOf(ConnectionException.class)
            .hasMessage("Connection billing: a PostgreSQL connection through Cloud SQL needs a database, because a PostgreSQL connection is to one database");
    }

    @Test
    void aSpecNeverShowsItsPassword()
    {
        ConnectionSpec jdbc = new ConnectionSpec.Jdbc("shop", Engine.MYSQL, "jdbc:mysql://localhost/shop", "reader", new Secret("s3cr3t-control"), Timeouts.DEFAULTS);

        assertThat(jdbc.toString()).doesNotContain("s3cr3t-control").contains("password=****");
        assertThat(new Secret("s3cr3t-control")).hasToString("****");
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
        MYSQL      | jdbc:mysql://reader:s3cr3t-control@localhost:3306/shop
        MYSQL      | jdbc:mysql://localhost/shop?useSSL=false&Password=s3cr3t-control
        MYSQL      | jdbc:mysql://localhost/shop?password2=s3cr3t-control
        MYSQL      | jdbc:mysql://(host=localhost,user=reader,password=s3cr3t-control)/shop
        MYSQL      | jdbc:mysql://address=(host=localhost)(password=s3cr3t-control)/shop
        POSTGRESQL | jdbc:postgresql://localhost/shop?USER=reader&password=s3cr3t-control
        POSTGRESQL | jdbc:postgresql://reader:s3cr3t-control@localhost/shop
        POSTGRESQL | jdbc:postgresql://localhost/shop?sslpassword=s3cr3t-control
        MYSQL      | jdbc:mysql://localhost/shop?trustCertificateKeyStorePassword=s3cr3t-control
        MYSQL      | jdbc:mysql://localhost/shop?x+=1&trustCertificateKeyStorePassword=s3cr3t-control
        MYSQL      | jdbc:mysql://localhost/shop?clientCertificateKeyStorePassword=s3cr3t-control
        """)
    void refusesCredentialsInTheUrlWithoutEchoingIt(Engine engine, String url)
    {
        ConnectionSpec spec = new ConnectionSpec.Jdbc("shop", engine, url, "reader", null, Timeouts.DEFAULTS);

        assertThatThrownBy(() -> Connections.open(spec, WITHOUT_DRIVERS))
            .isInstanceOf(ConnectionException.class)
            .hasMessageStartingWith("Connection shop: the URL holds ")
            .hasMessageContaining("set username and password on the connection instead")
            .hasMessageNotContaining("s3cr3t-control")
            .hasMessageNotContaining("localhost");
        assertThat(spec.toString()).doesNotContain("s3cr3t-control");
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
        MYSQL      | jdbc:mysql://localhost/shop?socketTimeout=0                    | socketTimeout
        MYSQL      | jdbc:mysql://localhost/shop?connectTimeout=0&autoReconnect=true | connectTimeout, autoReconnect
        MYSQL      | jdbc:mysql://localhost/shop?serverTimezone=Europe/Prague       | serverTimezone
        MYSQL      | jdbc:mysql://localhost/shop?connectionTimeZone=SERVER          | connectionTimeZone
        MYSQL      | jdbc:mysql://(host=localhost,sockettimeout=0)/shop             | sockettimeout
        POSTGRESQL | jdbc:postgresql://localhost/shop?socketTimeout=0               | socketTimeout
        POSTGRESQL | jdbc:postgresql://localhost/shop?loginTimeout=0&readOnlyMode=ignore | loginTimeout, readOnlyMode
        POSTGRESQL | jdbc:postgresql://localhost/shop?options=-c%20statement_timeout=0 | options
        MYSQL      | jdbc:mysql://localhost/shop?useConfigs=maxPerformance          | useConfigs
        """)
    void refusesUrlParametersThatUndoThePinnedSettings(Engine engine, String url, String names)
    {
        ConnectionSpec spec = new ConnectionSpec.Jdbc("shop", engine, url, "reader", null, Timeouts.DEFAULTS);

        assertThatThrownBy(() -> Connections.open(spec, WITHOUT_DRIVERS))
            .isInstanceOf(ConnectionException.class)
            .hasMessage("Connection shop: the URL holds the parameters " + names + ", which would change the timeouts, the read-only session or the driver"
                + " settings that this library sets; remove them, and set the timeouts on the connection");
    }

    @Test
    void acceptsUrlParametersThatPinNothing()
    {
        assertThat(JdbcUrl.problems("shop", Engine.MYSQL, "jdbc:mysql://localhost:3306/shop?useSSL=false&allowPublicKeyRetrieval=true")).isEmpty();
        assertThat(JdbcUrl.problems("shop", Engine.POSTGRESQL, "jdbc:postgresql://localhost:5432/shop?sslmode=require&loggerLevel=OFF")).isEmpty();
        assertThat(JdbcUrl.problems("shop", Engine.POSTGRESQL, "jdbc:postgresql:shop")).isEmpty();
    }

    @Test
    void redactsTheQueryAndAHostPartWithCredentials()
    {
        assertThat(JdbcUrl.redacted("jdbc:mysql://localhost:3306/shop")).isEqualTo("jdbc:mysql://localhost:3306/shop");
        assertThat(JdbcUrl.redacted("jdbc:mysql://localhost:3306/shop?password=s3cr3t-control")).isEqualTo("jdbc:mysql://localhost:3306/shop?****");
        assertThat(JdbcUrl.redacted("jdbc:mysql://reader:s3cr3t-control@localhost/shop")).isEqualTo("jdbc:mysql://****/shop");
        assertThat(JdbcUrl.redacted("jdbc:mysql://(host=localhost,password=s3cr3t-control)/shop?x=1")).isEqualTo("jdbc:mysql://****/shop?****");
        assertThat(JdbcUrl.redacted("jdbc:mysql://localhost/shop,password=s3cr3t-control")).isEqualTo("jdbc:mysql://****/****");
        assertThat(JdbcUrl.redacted("jdbc:postgresql:shop?password=s3cr3t-control")).isEqualTo("jdbc:postgresql:shop?****");
    }

    @Test
    void redactsATailOfTheQueryThatAParserQuotes()
    {
        // MySQL's parser quotes the rest of the URL from where it stopped, which is neither the URL nor its query.
        String url = "jdbc:mysql://localhost/shop?x+=1&marker=url-query-control";
        String message = "failed to parse the connection string near '+=1&marker=url-query-control'.";

        assertThat(JdbcUrl.redact(message, url)).isEqualTo("failed to parse the connection string near '****'.");
        assertThat(JdbcUrl.redact("near 'ontrol'", url)).isEqualTo("near 'ontrol'");
    }

    @Test
    void redactsADriverMessageThatQuotesTheUrlInTheWholeChain()
    {
        String url = "jdbc:postgresql://localhost:99999/shop?marker=url-query-control";
        SQLException driver = new SQLException("Unable to parse URL " + url, "08001", 1045, new IllegalStateException("bad port in " + url));
        driver.addSuppressed(new IllegalStateException("query was marker=url-query-control"));

        Throwable redacted = RedactedException.of(driver, url);

        assertThat(redacted).isExactlyInstanceOf(SQLException.class).hasMessage("Unable to parse URL jdbc:postgresql://localhost:99999/shop?****");
        assertThat(((SQLException) redacted).getSQLState()).isEqualTo("08001");
        assertThat(((SQLException) redacted).getErrorCode()).isEqualTo(1045);
        assertThat(redacted.getStackTrace()).isEqualTo(driver.getStackTrace());
        assertThat(redacted.getCause()).hasMessage("java.lang.IllegalStateException: bad port in jdbc:postgresql://localhost:99999/shop?****");
        assertThat(redacted.getSuppressed()).singleElement().extracting(Throwable::getMessage).isEqualTo("java.lang.IllegalStateException: query was ****");
        SQLException subclass = new SQLNonTransientConnectionException("cannot reach " + url, "08001");
        assertThat(RedactedException.of(subclass, url)).isExactlyInstanceOf(SQLException.class)
            .hasMessage("java.sql.SQLNonTransientConnectionException: cannot reach jdbc:postgresql://localhost:99999/shop?****");
        SQLException unrelated = new SQLException("Access denied");
        assertThat(RedactedException.of(unrelated, url)).isSameAs(unrelated);
    }

    @Test
    void givesTheDriversTheTimeoutsAndUtc()
    {
        Timeouts timeouts = new Timeouts(Duration.ofSeconds(15), Duration.ofSeconds(10), Duration.ofMillis(1500));

        assertThat(Map.copyOf(Connections.driverProperties(Engine.MYSQL, timeouts))).containsExactlyInAnyOrderEntriesOf(Map.of(
            "connectTimeout", "1500",
            "socketTimeout", "16500",
            "connectionTimeZone", "UTC",
            "autoReconnect", "false",
            "characterEncoding", "UTF-8"));
        assertThat(Map.copyOf(Connections.driverProperties(Engine.POSTGRESQL, timeouts))).containsExactlyInAnyOrderEntriesOf(Map.of(
            "connectTimeout", "2",
            "loginTimeout", "2",
            "socketTimeout", "17",
            "ApplicationName", "database-test-image"));
    }

    @Test
    void pinsPostgresSettingsWithSetConfigAndRoundsMysqlLockWaitsUp()
    {
        Timeouts timeouts = new Timeouts(Duration.ofMillis(2500), Duration.ofMillis(1200), Duration.ofSeconds(30));

        assertThat(PinnedSession.statements(Engine.POSTGRESQL, timeouts)).singleElement().asString()
            .startsWith("SELECT set_config(")
            .contains("set_config('search_path', '', false)", "set_config('statement_timeout', '2500', false)", "set_config('lock_timeout', '1200', false)")
            .doesNotContain("SET search_path");
        assertThat(PinnedSession.statements(Engine.MYSQL, timeouts)).contains("SET SESSION max_execution_time = 2500", "SET SESSION lock_wait_timeout = 2",
            "SET SESSION innodb_lock_wait_timeout = 2", "SET SESSION sql_quote_show_create = 1", "SET SESSION show_create_table_verbosity = OFF");
    }

    @Test
    void refusesATimeoutBelowOneMillisecond()
    {
        assertThatThrownBy(() -> new Timeouts(Duration.ZERO, Duration.ofSeconds(1), Duration.ofSeconds(1))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Timeouts(Duration.ofNanos(10), Duration.ofSeconds(1), Duration.ofSeconds(1))).isInstanceOf(IllegalArgumentException.class);
    }
}
