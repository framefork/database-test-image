package org.framefork.database.test.image.mysql.testing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.framefork.database.test.image.internal.archive.ArchiveException;
import org.framefork.database.test.image.internal.archive.HistoryReader;
import org.framefork.database.test.image.internal.archive.HistoryRow;
import org.framefork.database.test.image.internal.connection.ConnectionSpec;
import org.framefork.database.test.image.internal.connection.Connections;
import org.framefork.database.test.image.internal.connection.Engine;
import org.framefork.database.test.image.internal.connection.Secret;
import org.framefork.database.test.image.internal.connection.Timeouts;
import org.framefork.database.test.image.internal.data.DataRowsException;
import org.framefork.database.test.image.internal.data.DataRowsGenerator;
import org.framefork.database.test.image.internal.data.DataSelection;
import org.framefork.database.test.image.internal.data.DataTable;
import org.framefork.database.test.image.internal.schema.BuildLog;
import org.framefork.database.test.image.internal.schema.DatabaseSelection;
import org.framefork.database.test.image.internal.schema.Definers;
import org.framefork.database.test.image.internal.schema.SchemaScriptGenerator;
import org.framefork.database.test.image.internal.schema.SchemaScriptRequest;
import org.framefork.database.test.image.internal.schema.SchemaScripts;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.testcontainers.images.builder.Transferable;
import org.testcontainers.mysql.MySQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * Copies rows of an invented production server into scripts, loads them through the official image's entrypoint, as an image build does, and compares the
 * rows of source and target.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
abstract class MySqlDataRowsSuite
{

    private static final String ROOT_PASSWORD = "source-root";

    private static final String HISTORY_COLUMNS = "(installed_rank int PRIMARY KEY, version varchar(50), description varchar(200) NOT NULL, type varchar(20) NOT NULL,"
        + " script varchar(1000) NOT NULL, checksum int, installed_by varchar(100) NOT NULL, installed_on timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,"
        + " execution_time int NOT NULL, success tinyint(1) NOT NULL)";

    private MySQLContainer source;

    abstract String image();

    @BeforeAll
    void start() throws SQLException
    {
        source = new MySQLContainer(DockerImageName.parse(image()).asCompatibleSubstituteFor("mysql"));
        source.withTmpFs(Map.of("/var/lib/mysql", "rw"));
        source.withLabel("purpose", "database-test-image-data-test");
        source.withDatabaseName("shop");
        source.withPassword(ROOT_PASSWORD);
        source.start();
        try (Connection root = root(); Statement statement = root.createStatement()) {
            for (String sql : List.of(
                "CREATE DATABASE ref",
                "CREATE TABLE shop.all_types (id int PRIMARY KEY, ti tinyint, flag tinyint(1), si smallint, mi mediumint, bi bigint unsigned, dc decimal(20,6),"
                    + " fl float, db double, bt bit(10), d date, dt datetime(6), ts timestamp(3) NULL, tm time(6), yr year, ch char(5), vc varchar(100), tx text,"
                    + " lt longtext, latin varchar(50) CHARACTER SET latin1, en enum('a','b c'), st set('x','y','z'), bn binary(4), vb varbinary(20), bl blob,"
                    + " js json, geo geometry, g int AS (id * 2) STORED, v int AS (id + 1) VIRTUAL, inv int INVISIBLE, gi int AS (id * 3) VIRTUAL INVISIBLE)",
                "SET SESSION sql_mode = ''",
                "INSERT INTO shop.all_types (id, ti, flag, si, mi, bi, dc, fl, db, bt, d, dt, ts, tm, yr, ch, vc, tx, lt, latin, en, st, bn, vb, bl, js, geo, inv) VALUES"
                    + " (1, -128, 1, -32768, 8388607, 18446744073709551615, -12345678901234.123456, 3.4e38, 1.7976931348623157e308, b'1010101010',"
                    + " '0000-00-00', '0000-00-00 00:00:00', '2024-02-29 23:59:59.999', '838:59:59.000000', 2155, 'ab',"
                    + " 'x\\r\\ny\\0z ''q'' \"d\" \\\\ back', 'Příliš žluťoučký kůň 😀\\r\\n', REPEAT('long ', 5000),"
                    + " 'café', 'b c', 'z,x', 0x000A0D27, 0x5C00, 0x00FF0D0A, '{\"b\": [1, \"č\"], \"a\": {\"z\": null}}', ST_GeomFromText('POINT(1 2)'), 7),"
                    + " (2, NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL,"
                    + " NULL, NULL, NULL),"
                    + " (3, 0, 0, 0, 0, 0, 0.5, -1.5e-30, 0.1, b'0', '2024-00-15', '1000-01-01 00:00:00', '1970-01-01 00:00:01', '-25:30:00.5', 1901, '', '', '', '',"
                    + " '', 'a', '', X'', X'', X'', '[]', ST_GeomFromText('LINESTRING(0 0, 1 1)'), 0)",
                "SET SESSION sql_mode = DEFAULT",
                "CREATE TABLE shop.floats (id int PRIMARY KEY, f float)",
                // Strict mode refuses 3.4028235e38, the shortest text of the largest float, as its decimal value is above it; without, it rounds down to it.
                "SET SESSION sql_mode = ''",
                "INSERT INTO shop.floats VALUES (1, 16777216), (2, 123456792), (3, 1.0000001), (4, 0.33333334), (5, 3.4028235e38), (6, -1.0000001e-30)",
                "SET SESSION sql_mode = DEFAULT",
                "SET SESSION sql_generate_invisible_primary_key = ON",
                "CREATE TABLE shop.gipk (name varchar(20))",
                "SET SESSION sql_generate_invisible_primary_key = OFF",
                "INSERT INTO shop.gipk VALUES ('first'), ('second')",
                "CREATE TABLE shop.counters (id int AUTO_INCREMENT PRIMARY KEY, name varchar(20))",
                "CREATE TABLE shop.empty_counters (id int AUTO_INCREMENT PRIMARY KEY, name varchar(20))",
                "SET SESSION sql_mode = 'NO_AUTO_VALUE_ON_ZERO'",
                "INSERT INTO shop.counters VALUES (0, 'zero'), (5, 'five'), (9, 'nine')",
                "SET SESSION sql_mode = DEFAULT",
                "CREATE TABLE shop.audit_log (id int AUTO_INCREMENT PRIMARY KEY, message varchar(200) NOT NULL)",
                "CREATE TRIGGER shop.counters_ai AFTER INSERT ON shop.counters FOR EACH ROW INSERT INTO shop.audit_log (message) VALUES (CONCAT('counter ', NEW.id))",
                "CREATE TABLE shop.parents (id int PRIMARY KEY)",
                "CREATE TABLE shop.children (id int PRIMARY KEY, parent_id int NOT NULL, CONSTRAINT fk_children_parent FOREIGN KEY (parent_id) REFERENCES shop.parents (id))",
                "INSERT INTO shop.parents VALUES (1), (2)",
                "INSERT INTO shop.children VALUES (10, 1), (20, 2)",
                "CREATE TABLE shop.countries (code char(2) PRIMARY KEY, name varchar(50) NOT NULL)",
                "INSERT INTO shop.countries VALUES ('AT', 'Austria'), ('CZ', 'Czechia'), ('DE', 'Germany'), ('SK', 'Slovakia')",
                "CREATE VIEW shop.v_countries AS SELECT code FROM shop.countries",
                "CREATE TABLE shop.no_pk (a int)",
                "CREATE TABLE shop.huge (id int PRIMARY KEY)",
                "SET SESSION cte_max_recursion_depth = 200000",
                "INSERT INTO shop.huge WITH RECURSIVE s (n) AS (SELECT 1 UNION ALL SELECT n + 1 FROM s WHERE n < 150000) SELECT n FROM s",
                "ANALYZE TABLE shop.huge",
                "CREATE TABLE shop.flyway_schema_history " + HISTORY_COLUMNS,
                "INSERT INTO shop.flyway_schema_history VALUES (1, '1', 'init', 'SQL', 'V1__init.sql', 123456789, 'deploy', '2024-01-02 10:00:00', 812, 1),"
                    + " (2, '2', 'add orders', 'SQL', 'V2__add_orders.sql', -98765432, 'deploy', '2024-03-06 08:12:44', 95, 1)",
                "CREATE TABLE ref.schema_history " + HISTORY_COLUMNS,
                "INSERT INTO ref.schema_history VALUES (1, '20240101120000', 'regions', 'SQL', 'V20240101120000__regions.sql', 42, 'deploy', '2024-01-01 12:00:00', 3, 1)",
                "CREATE TABLE ref.empty_history " + HISTORY_COLUMNS)) {
                statement.execute(sql);
            }
        }
    }

    @AfterAll
    void stop()
    {
        source.stop();
    }

    @Test
    void copiesEveryValueSoThatSourceAndTargetRowsAreEqual() throws SQLException
    {
        List<DataTable> shopTables = List.of(
            DataTable.rows("children"),
            DataTable.rows("parents"),
            DataTable.rows("all_types"),
            DataTable.rows("floats"),
            DataTable.rows("gipk"),
            DataTable.rows("counters"),
            DataTable.rows("empty_counters"),
            new DataTable("countries", "code IN ('CZ', 'SK')", 50, false),
            DataTable.history("flyway_schema_history"));
        DataSelection shop = new DataSelection(shop(DataSelection.historyTables(shopTables)), shopTables);
        DataSelection ref = new DataSelection(ref(List.of("schema_history")), List.of(DataTable.history("schema_history")));
        CollectingLog log = new CollectingLog();
        SchemaScripts scripts;
        String data;
        try (Connection connection = open()) {
            scripts = SchemaScriptGenerator.generate(request(shop.database(), ref.database()), Map.of("source", connection), log);
            data = DataRowsGenerator.generate(Engine.MYSQL, List.of(shop, ref), scripts, Map.of("source", connection), log);
        }

        assertThat(data).isNotNull()
            .startsWith("""
                -- Generated by database-test-image. Do not edit: the next build overwrites this file.
                -- Source: database shop of the connection source
                -- Source: database ref of the connection source

                SET NAMES utf8mb4;
                SET time_zone = '+00:00';
                """)
            .contains("-- shop.empty_counters: no rows\n", "INSERT INTO `shop`.`gipk` (`my_row_id`, `name`) VALUES\n(1, 'first'),\n(2, 'second');\n")
            .doesNotContain("`g`", "`v`", "`gi`", "'AT'", "huge");
        assertThat(log.infos).contains(
            "source.shop: 2 rows of children",
            "source.shop: 3 rows of all_types",
            "source.shop: 0 rows of empty_counters",
            "source.shop: 2 rows of countries",
            "source.shop: 2 rows of flyway_schema_history",
            "source.ref: 1 rows of schema_history");

        try (MySQLContainer target = load(scripts, data); Connection root = DriverManager.getConnection(target.getJdbcUrl(), "root", "test");
            Connection sourceRoot = root(); Statement statement = root.createStatement()) {
            for (String table : List.of("shop.children", "shop.parents", "shop.all_types", "shop.counters", "shop.flyway_schema_history", "ref.schema_history")) {
                assertThat(rows(root, table, "1")).as(table).isEqualTo(rows(sourceRoot, table, "1")).isNotEmpty();
            }
            String floats = "SELECT GROUP_CONCAT(CAST(f AS DOUBLE) ORDER BY id SEPARATOR ' ') FROM shop.floats";
            try (Statement sourceStatement = sourceRoot.createStatement()) {
                assertThat(single(statement, floats)).as("a float keeps every bit, not six digits").isEqualTo(single(sourceStatement, floats)).startsWith("16777216 123456792 ");
            }
            assertThat(rows(root, "shop.gipk", "my_row_id")).isEqualTo(rows(sourceRoot, "shop.gipk", "my_row_id")).hasSize(2);
            assertThat(single(statement, "SELECT GROUP_CONCAT(CONCAT(code, '=', name) ORDER BY code) FROM shop.countries")).isEqualTo("CZ=Czechia,SK=Slovakia");
            assertThat(single(statement, "SELECT COUNT(*) FROM shop.audit_log")).as("no trigger fired while the rows loaded").isEqualTo("0");

            statement.execute("INSERT INTO shop.counters (name) VALUES ('next')");
            statement.execute("INSERT INTO shop.empty_counters (name) VALUES ('first')");
            assertThat(single(statement, "SELECT MAX(id) FROM shop.counters")).isEqualTo("10");
            assertThat(single(statement, "SELECT id FROM shop.empty_counters")).isEqualTo("1");
            assertThat(single(statement, "SELECT message FROM shop.audit_log")).isEqualTo("counter 10");
        }
    }

    @Test
    void twoGenerationsGiveIdenticalScripts() throws SQLException
    {
        List<DataTable> tables = List.of(DataTable.rows("all_types"), DataTable.rows("gipk"));
        DataSelection shop = new DataSelection(shop(List.of()), tables);
        try (Connection connection = open()) {
            SchemaScripts scripts = SchemaScriptGenerator.generate(request(shop.database()), Map.of("source", connection), new CollectingLog());
            String first = DataRowsGenerator.generate(Engine.MYSQL, List.of(shop), scripts, Map.of("source", connection), new CollectingLog());
            String second = DataRowsGenerator.generate(Engine.MYSQL, List.of(shop), scripts, Map.of("source", connection), new CollectingLog());
            assertThat(second).isEqualTo(first);
        }
    }

    @Test
    void tablesThatCannotBeCopiedFailBeforeAnyRowIsRead() throws SQLException
    {
        List<DataTable> tables = List.of(DataTable.rows("v_countries"), DataTable.rows("no_pk"), DataTable.rows("orders"), DataTable.rows("countries"));
        DataSelection shop = new DataSelection(shop(List.of()), tables);
        try (Connection connection = open()) {
            SchemaScripts scripts = SchemaScriptGenerator.generate(request(shop.database()), Map.of("source", connection), new CollectingLog());
            assertThatThrownBy(() -> DataRowsGenerator.generate(Engine.MYSQL, List.of(shop), scripts, Map.of("source", connection), new CollectingLog()))
                .isInstanceOf(DataRowsException.class)
                .hasMessage("""
                    source.shop: the data table v_countries is a view; copy the rows of the tables it reads
                    source.shop: the data table no_pk has no primary key, which orders its rows so that the same data always gives the same image
                    source.shop: the data table orders is not in the image; include it in the schema selection, or remove it from the data tables""");
        }
    }

    @Test
    void theSizeGuardFailsBeforeAnyRowIsRead() throws SQLException
    {
        // The cap of countries would fail too, if its rows were read.
        List<DataTable> tables = List.of(DataTable.rows("huge"), new DataTable("countries", null, 1, false));
        DataSelection shop = new DataSelection(shop(List.of()), tables);
        try (Connection connection = open()) {
            SchemaScripts scripts = SchemaScriptGenerator.generate(request(shop.database()), Map.of("source", connection), new CollectingLog());
            assertThatThrownBy(() -> DataRowsGenerator.generate(Engine.MYSQL, List.of(shop), scripts, Map.of("source", connection), new CollectingLog()))
                .isInstanceOf(DataRowsException.class)
                .hasMessageStartingWith("source.shop: the data table huge has about ")
                .hasMessageEndingWith(" rows, more than 100000. The estimate covers the whole table, so where and maxRows do not lower it. Pick a table under the limit, or insert these rows in the test setup")
                .hasMessageNotContaining("countries");
        }
    }

    @Test
    void moreRowsThanTheCapAndAnEmptyHistoryFail() throws SQLException
    {
        DataSelection shop = new DataSelection(shop(List.of()), List.of(new DataTable("countries", null, 3, false)));
        DataSelection ref = new DataSelection(ref(List.of("empty_history")), List.of(DataTable.history("empty_history")));
        try (Connection connection = open()) {
            SchemaScripts scripts = SchemaScriptGenerator.generate(request(shop.database(), ref.database()), Map.of("source", connection), new CollectingLog());
            assertThatThrownBy(() -> DataRowsGenerator.generate(Engine.MYSQL, List.of(shop, ref), scripts, Map.of("source", connection), new CollectingLog()))
                .isInstanceOf(DataRowsException.class)
                .hasMessage("""
                    source.shop: the data table countries has more than 3 rows that match. Raise maxRows or narrow the where; nothing is truncated
                    source.ref: the history table empty_history is empty, so the tests would run every migration from scratch""");
        }
    }

    @Test
    void theMigrationHistoryIsReadInTheOrderFlywayWroteIt() throws SQLException
    {
        try (Connection connection = open()) {
            assertThat(HistoryReader.read(connection, Engine.MYSQL, "shop", "flyway_schema_history", "source.shop.flyway_schema_history")).containsExactly(
                new HistoryRow(1, "1", "SQL", 123456789, true),
                new HistoryRow(2, "2", "SQL", -98765432, true));
            assertThatThrownBy(() -> HistoryReader.read(connection, Engine.MYSQL, "shop", "no_history", "source.shop.no_history"))
                .isInstanceOf(ArchiveException.class)
                .hasMessageStartingWith("Cannot read the migration history source.shop.no_history: ");
        }
    }

    private static SchemaScriptRequest request(DatabaseSelection... databases)
    {
        return new SchemaScriptRequest(Engine.MYSQL, List.of(databases), "test", Definers.KEEP);
    }

    private static DatabaseSelection shop(List<String> historyTables)
    {
        return new DatabaseSelection("source", "shop", List.of("all_types", "floats", "gipk", "*counters", "audit_log", "parents", "children", "countries", "v_countries", "no_pk",
            "huge"), List.of(), DatabaseSelection.DEFAULT_KINDS, historyTables);
    }

    private static DatabaseSelection ref(List<String> historyTables)
    {
        return new DatabaseSelection("source", "ref", List.of("*history"), List.of(), DatabaseSelection.DEFAULT_KINDS, historyTables);
    }

    /** Starts the official image with the scripts in its init directory; the start fails when a script fails. */
    private MySQLContainer load(SchemaScripts scripts, @Nullable String data)
    {
        MySQLContainer target = new MySQLContainer(DockerImageName.parse(image()).asCompatibleSubstituteFor("mysql"));
        target.withTmpFs(Map.of("/var/lib/mysql", "rw"));
        target.withLabel("purpose", "database-test-image-data-test");
        target.withDatabaseName("shop");
        target.withUsername("test");
        target.withPassword("test");
        target.withCopyToContainer(Transferable.of(scripts.schema()), "/docker-entrypoint-initdb.d/10-schema.sql");
        if (data != null) {
            target.withCopyToContainer(Transferable.of(data), "/docker-entrypoint-initdb.d/20-data.sql");
        }
        String triggers = scripts.triggers();
        if (triggers != null) {
            target.withCopyToContainer(Transferable.of(triggers), "/docker-entrypoint-initdb.d/30-triggers.sql");
        }
        try {
            target.start();
        } catch (RuntimeException e) {
            String logs = target.getLogs();
            target.stop();
            throw new AssertionError("The scripts do not load:\n" + logs, e);
        }
        return target;
    }

    /**
     * Every row of the table, each column, generated and invisible ones included, as the hexadecimal bytes of its value, joined by {@code |}, ordered by the
     * given columns.
     */
    private static List<String> rows(Connection connection, String table, String orderBy) throws SQLException
    {
        String[] parts = table.split("\\.");
        List<String> columns = new ArrayList<>();
        try (PreparedStatement statement = connection.prepareStatement(
            "SELECT COLUMN_NAME FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = ? AND TABLE_NAME = ? ORDER BY ORDINAL_POSITION")) {
            statement.setString(1, parts[0]);
            statement.setString(2, parts[1]);
            try (ResultSet rs = statement.executeQuery()) {
                while (rs.next()) {
                    columns.add("IFNULL(HEX(CAST(`" + rs.getString(1) + "` AS BINARY)), 'NULL')");
                }
            }
        }
        List<String> rows = new ArrayList<>();
        try (Statement statement = connection.createStatement();
            ResultSet rs = statement.executeQuery("SELECT CONCAT_WS('|', " + String.join(", ", columns) + ") FROM " + table + " ORDER BY " + orderBy)) {
            while (rs.next()) {
                rows.add(rs.getString(1));
            }
        }
        return rows;
    }

    private Connection open()
    {
        return Connections.open(new ConnectionSpec.Jdbc("source", Engine.MYSQL, source.getJdbcUrl(), "root", new Secret(ROOT_PASSWORD), Timeouts.DEFAULTS),
            getClass().getClassLoader());
    }

    private Connection root() throws SQLException
    {
        return DriverManager.getConnection(source.getJdbcUrl(), "root", ROOT_PASSWORD);
    }

    private static String single(Statement statement, String sql) throws SQLException
    {
        try (ResultSet rs = statement.executeQuery(sql)) {
            assertThat(rs.next()).as(sql).isTrue();
            String value = rs.getString(1);
            assertThat(rs.next()).as(sql).isFalse();
            return value;
        }
    }

    private static final class CollectingLog implements BuildLog
    {

        private final List<String> infos = new ArrayList<>();

        private final List<String> warnings = new ArrayList<>();

        @Override
        public void info(String message)
        {
            infos.add(message);
        }

        @Override
        public void warn(String message)
        {
            warnings.add(message);
        }
    }
}
