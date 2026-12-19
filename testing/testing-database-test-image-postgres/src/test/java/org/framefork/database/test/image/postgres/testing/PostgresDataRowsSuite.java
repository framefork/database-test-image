package org.framefork.database.test.image.postgres.testing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.Connection;
import java.sql.DriverManager;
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
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.images.builder.Transferable;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * Copies rows of an invented production database into scripts, loads them through the official image's entrypoint, as an image build does, and compares
 * the rows of source and target.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
abstract class PostgresDataRowsSuite
{

    private static final String PASSWORD = "source-password";

    private static final String HISTORY_COLUMNS = "(installed_rank int PRIMARY KEY, version varchar(50), description varchar(200) NOT NULL, type varchar(20) NOT NULL,"
        + " script varchar(1000) NOT NULL, checksum int, installed_by varchar(100) NOT NULL, installed_on timestamp NOT NULL DEFAULT now(),"
        + " execution_time int NOT NULL, success boolean NOT NULL)";

    private PostgreSQLContainer source;

    abstract String image();

    @BeforeAll
    void start() throws SQLException
    {
        source = new PostgreSQLContainer(DockerImageName.parse(image()).asCompatibleSubstituteFor("postgres"));
        source.setWaitStrategy(Wait.forSuccessfulCommand("pg_isready --host=127.0.0.1"));
        source.withTmpFs(Map.of("/var/lib/postgresql", "rw"));
        source.withLabel("purpose", "database-test-image-data-test");
        source.withDatabaseName("shop");
        source.withPassword(PASSWORD);
        source.withCommand("postgres", "-c", "fsync=off", "-c", "TimeZone=Asia/Tokyo");
        source.start();
        List<String> statements = new ArrayList<>(List.of(
            "CREATE SCHEMA app",
            "CREATE SCHEMA ref",
            "CREATE TYPE app.mood AS ENUM ('sad', 'happy')",
            "CREATE DOMAIN app.positive AS int CHECK (VALUE > 0)",
            "CREATE TYPE app.pair AS (a int, b text)",
            "CREATE TABLE app.all_types (id int PRIMARY KEY, si smallint, bi bigint, nu numeric(30,10), re real, dp double precision, bo boolean, tx text,"
                + " vc varchar(50), ch char(5), by bytea, d date, ts timestamp(6), tz timestamptz, tm time, ttz timetz, iv interval, u uuid, j json, jb jsonb,"
                + " ia int[], ta text[], r int4range, tr tstzrange, mo app.mood, po app.positive, pa app.pair, ip inet, ci cidr, mac macaddr, bits bit(4),"
                + " vb varbit, tv tsvector, x xml, pt point, g int GENERATED ALWAYS AS (id * 2) STORED)",
            "INSERT INTO app.all_types VALUES (1, -32768, 9223372036854775807, -12345678901234567890.0123456789, 'NaN', '-Infinity', true,"
                + " E'x\\r\\ny ''q'' \"d\" \\\\ back č 😀', 'Příliš žluťoučký', 'ab', '\\x000a0d275c'::bytea,"
                + " '0044-03-15 BC', 'infinity', '2024-02-29 23:59:59.123456+05:30', '24:00:00', '12:30:00+02', '1 year 2 mons 3 days 04:05:06.789',"
                + " 'a0eebc99-9c0b-4ef8-bb6d-6bb9bd380a11', '{\"b\": 1,  \"a\": [1, \"č\"], \"b\": 2}', '{\"b\": 1, \"a\": [1, \"č\"]}',"
                + " '{1,NULL,3}', '{\"a,b\",\"c\\\"d\",NULL,\"e''f\",\"\"}', '[1,10)', '[2024-01-01 00:00+00,)', 'happy', 5, '(1,\"x y\")', '192.168.0.1/24',"
                + " '10.0.0.0/8', '08:00:2b:01:02:03', B'1010', B'1', 'a fat cat', '<a>b &amp; c</a>', '(1.5,-2)')",
            "INSERT INTO app.all_types (id) VALUES (2)",
            "INSERT INTO app.all_types (id, re, dp, tx, by, ia, ta, nu) VALUES (3, 0.1, 1e-300, '', '\\x'::bytea, '{}', '{{a,b},{c,d}}', 0)",
            "CREATE TABLE app.orders (id bigint GENERATED ALWAYS AS IDENTITY (START WITH 1000 MINVALUE 1) PRIMARY KEY, note text)",
            "INSERT INTO app.orders OVERRIDING SYSTEM VALUE VALUES (1, 'one'), (2, 'two')",
            "CREATE TABLE app.empty_orders (id bigint GENERATED ALWAYS AS IDENTITY (START WITH 1000 MINVALUE 1) PRIMARY KEY, note text)",
            "CREATE TABLE app.customers (id serial PRIMARY KEY, name text NOT NULL)",
            "INSERT INTO app.customers (name) VALUES ('a'), ('b'), ('c')",
            "CREATE TABLE app.notes (id int GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY, body text)",
            "INSERT INTO app.notes VALUES (5, 'five')",
            "CREATE TABLE app.descending (id int GENERATED BY DEFAULT AS IDENTITY (INCREMENT BY -1 START WITH -1 MAXVALUE -1) PRIMARY KEY)",
            "INSERT INTO app.descending VALUES (DEFAULT), (DEFAULT), (DEFAULT)",
            "CREATE TABLE app.excluded_parent (id serial PRIMARY KEY)",
            "CREATE TABLE app.shares_seq (id int PRIMARY KEY DEFAULT nextval('app.excluded_parent_id_seq'), note text)",
            "INSERT INTO app.shares_seq (note) VALUES ('x'), ('y'), ('z')",
            "CREATE TABLE app.events (id bigint NOT NULL, created timestamptz NOT NULL, PRIMARY KEY (id, created)) PARTITION BY RANGE (created)",
            "CREATE TABLE app.events_2023 PARTITION OF app.events FOR VALUES FROM ('2023-01-01 00:00:00+00') TO ('2024-01-01 00:00:00+00')",
            "CREATE TABLE app.events_2024 PARTITION OF app.events FOR VALUES FROM ('2024-01-01 00:00:00+00') TO ('2025-01-01 00:00:00+00')",
            "INSERT INTO app.events VALUES (1, '2023-05-01 10:00+00'), (2, '2024-05-01 10:00+00')",
            "CREATE TABLE app.base (id int PRIMARY KEY, name text)",
            "CREATE TABLE app.derived (extra int) INHERITS (app.base)",
            "INSERT INTO app.base VALUES (1, 'base')",
            "INSERT INTO app.derived VALUES (2, 'derived', 7)",
            "CREATE TABLE app.parents (id int PRIMARY KEY)",
            "CREATE TABLE app.children (id int PRIMARY KEY, parent_id int NOT NULL REFERENCES app.parents (id))",
            "INSERT INTO app.parents VALUES (1), (2)",
            "INSERT INTO app.children VALUES (10, 1), (20, 2)",
            "CREATE TABLE app.audit (id int)",
            "CREATE TABLE app.guarded (id int PRIMARY KEY, val text)",
            "INSERT INTO app.guarded VALUES (1, 'original')",
            "CREATE FUNCTION app.change() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN NEW.val := 'changed'; RETURN NEW; END $$",
            "CREATE TRIGGER guarded_change BEFORE INSERT ON app.guarded FOR EACH ROW EXECUTE FUNCTION app.change()",
            "CREATE RULE guarded_audit AS ON INSERT TO app.guarded DO ALSO INSERT INTO app.audit VALUES (NEW.id)",
            "CREATE MATERIALIZED VIEW app.mv_customers AS SELECT count(*) AS n FROM app.customers",
            "CREATE MATERIALIZED VIEW app.mv_double AS SELECT n * 2 AS n FROM app.mv_customers",
            "CREATE TABLE app.countries (code text PRIMARY KEY, name text NOT NULL)",
            "INSERT INTO app.countries VALUES ('AT', 'Austria'), ('CZ', 'Czechia'), ('DE', 'Germany'), ('SK', 'Slovakia')",
            "CREATE VIEW app.v_countries AS SELECT code FROM app.countries",
            "CREATE TABLE app.no_pk (a int)",
            "CREATE TABLE app.huge (id int PRIMARY KEY)",
            "INSERT INTO app.huge SELECT generate_series(1, 150000)",
            "ANALYZE app.huge",
            "CREATE TABLE app.secret (id int PRIMARY KEY)",
            "INSERT INTO app.secret VALUES (1)",
            "ALTER TABLE app.secret ENABLE ROW LEVEL SECURITY",
            "CREATE ROLE reader LOGIN PASSWORD 'reader-password'",
            "GRANT USAGE ON SCHEMA app TO reader",
            "GRANT SELECT ON app.secret TO reader",
            "CREATE TABLE app.flyway_schema_history " + HISTORY_COLUMNS,
            "INSERT INTO app.flyway_schema_history VALUES (1, '1', 'init', 'SQL', 'V1__init.sql', 123456789, 'deploy', '2024-01-02 10:00:00', 812, true),"
                + " (2, '2', 'add orders', 'SQL', 'V2__add_orders.sql', -98765432, 'deploy', '2024-03-06 08:12:44', 95, true)",
            "CREATE TABLE ref.schema_history " + HISTORY_COLUMNS,
            "INSERT INTO ref.schema_history VALUES (1, '20240101120000', 'regions', 'SQL', 'V20240101120000__regions.sql', 42, 'deploy', '2024-01-01 12:00:00', 3, true)",
            "CREATE TABLE ref.empty_history " + HISTORY_COLUMNS,
            "CREATE SEQUENCE app.numbered_seq",
            "CREATE TABLE app.numbered (id numeric(12,0) PRIMARY KEY DEFAULT nextval('app.numbered_seq'), note text)",
            "INSERT INTO app.numbered (note) VALUES ('a'), ('b'), ('c')",
            "CREATE SEQUENCE app.scaled_seq",
            "CREATE TABLE app.scaled (id bigint PRIMARY KEY DEFAULT nextval('app.scaled_seq') * 10, note text)",
            "INSERT INTO app.scaled (note) VALUES ('a'), ('b'), ('c')",
            "CREATE SEQUENCE app.coded_seq",
            "CREATE TABLE app.coded (code text PRIMARY KEY DEFAULT 'C' || nextval('app.coded_seq'))",
            "INSERT INTO app.coded DEFAULT VALUES",
            "CREATE SCHEMA ext",
            "CREATE EXTENSION citext SCHEMA ext",
            "CREATE TABLE app.emails (id int PRIMARY KEY, email ext.citext NOT NULL)",
            "INSERT INTO app.emails VALUES (1, 'Alice@Example.com'), (2, 'bob@example.com')",
            // Production's search_path finds the unqualified table in the function's body; the data script must too, or the check fails while rows load.
            "SET search_path = app, public",
            "CREATE TABLE limits (len int PRIMARY KEY)",
            "CREATE FUNCTION short_enough(v text) RETURNS boolean LANGUAGE sql AS $$ SELECT length(v) <= (SELECT coalesce(max(len), 100) FROM limits) $$",
            "CREATE TABLE labeled (id int PRIMARY KEY, label text CHECK (short_enough(label)))",
            "INSERT INTO labeled VALUES (1, 'short')",
            "RESET search_path"));
        if (!image().startsWith("postgres:17")) {
            statements.add("ALTER TABLE app.all_types ADD COLUMN gv int GENERATED ALWAYS AS (id * 3) VIRTUAL");
        }
        try (Connection owner = owner(); Statement statement = owner.createStatement()) {
            for (String sql : statements) {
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
        List<DataTable> appTables = List.of(
            DataTable.rows("children"),
            DataTable.rows("parents"),
            DataTable.rows("all_types"),
            DataTable.rows("orders"),
            DataTable.rows("empty_orders"),
            DataTable.rows("customers"),
            DataTable.rows("notes"),
            DataTable.rows("descending"),
            DataTable.rows("shares_seq"),
            DataTable.rows("events"),
            DataTable.rows("base"),
            DataTable.rows("guarded"),
            DataTable.rows("numbered"),
            DataTable.rows("scaled"),
            DataTable.rows("coded"),
            DataTable.rows("labeled"),
            new DataTable("emails", "email = 'ALICE@example.com'", 50, false),
            new DataTable("countries", "code IN ('CZ', 'SK')", 50, false),
            DataTable.history("flyway_schema_history"));
        DataSelection app = new DataSelection(app(DataSelection.historyTables(appTables)), appTables);
        DataSelection ref = new DataSelection(ref(List.of("schema_history")), List.of(DataTable.history("schema_history")));
        CollectingLog log = new CollectingLog();
        SchemaScripts scripts;
        String data;
        try (Connection connection = open(source.getUsername(), PASSWORD)) {
            scripts = SchemaScriptGenerator.generate(request(app.database(), ref.database()), Map.of("source", connection), log);
            data = DataRowsGenerator.generate(Engine.POSTGRESQL, List.of(app, ref), scripts, Map.of("source", connection), log);
        }

        assertThat(data).isNotNull()
            .contains("INSERT INTO \"app\".\"orders\" (\"id\", \"note\") OVERRIDING SYSTEM VALUE VALUES\n('1', 'one'),\n('2', 'two');\n",
                "-- app.empty_orders: no rows\n", "SET search_path = \"app\", \"ref\", \"ext\", \"public\";\n",
                "INSERT INTO \"app\".\"emails\" (\"id\", \"email\") VALUES\n('1', 'Alice@Example.com');\n", "REFRESH MATERIALIZED VIEW \"app\".\"mv_customers\";\nREFRESH MATERIALIZED VIEW \"app\".\"mv_double\";\n")
            .doesNotContain("\"g\"", "\"gv\"", "'AT'", "derived");
        assertThat(log.infos).contains(
            "source.app: 3 rows of all_types",
            "source.app: 2 rows of events",
            "source.app: 1 rows of base",
            "source.app: 2 rows of countries",
            "source.app: 1 rows of emails",
            "source.ref: 1 rows of schema_history");

        try (PostgreSQLContainer target = load(scripts, data); Connection test = DriverManager.getConnection(target.getJdbcUrl(), "test", "test");
            Connection owner = owner(); Statement statement = test.createStatement()) {
            for (String table : List.of("app.children", "app.parents", "app.all_types", "app.orders", "app.customers", "app.notes", "app.descending", "app.shares_seq",
                "app.events", "ONLY app.base", "app.numbered", "app.scaled", "app.coded", "app.labeled", "app.flyway_schema_history", "ref.schema_history")) {
                assertThat(rows(test, table)).as(table).isEqualTo(rows(owner, table)).isNotEmpty();
            }
            assertThat(rows(test, "app.guarded")).as("no trigger fired while the rows loaded").containsExactly("(1,original)");
            assertThat(single(statement, "SELECT count(*) FROM app.audit")).as("no rule fired while the rows loaded").isEqualTo("0");
            assertThat(single(statement, "SELECT string_agg(code || '=' || name, ',' ORDER BY code) FROM app.countries")).isEqualTo("CZ=Czechia,SK=Slovakia");
            assertThat(single(statement, "SELECT n FROM app.mv_double")).isEqualTo("6");

            assertThat(single(statement, "INSERT INTO app.orders (note) VALUES ('next') RETURNING id")).isEqualTo("3");
            assertThat(single(statement, "INSERT INTO app.empty_orders (note) VALUES ('first') RETURNING id")).isEqualTo("1000");
            assertThat(single(statement, "INSERT INTO app.customers (name) VALUES ('d') RETURNING id")).isEqualTo("4");
            assertThat(single(statement, "INSERT INTO app.notes (body) VALUES ('six') RETURNING id")).isEqualTo("6");
            assertThat(single(statement, "INSERT INTO app.descending DEFAULT VALUES RETURNING id")).isEqualTo("-4");
            assertThat(single(statement, "INSERT INTO app.shares_seq (note) VALUES ('w') RETURNING id")).isEqualTo("4");
            assertThat(single(statement, "INSERT INTO app.guarded VALUES (2, 'x') RETURNING val")).isEqualTo("changed");
            assertThat(single(statement, "INSERT INTO app.numbered (note) VALUES ('d') RETURNING id")).isEqualTo("4");
            assertThat(single(statement, "INSERT INTO app.scaled (note) VALUES ('d') RETURNING id")).as("the sequence moved to the highest id").isEqualTo("310");
        }
    }

    @Test
    void tablesThatCannotBeCopiedFailBeforeAnyRowIsRead() throws SQLException
    {
        List<DataTable> tables = List.of(DataTable.rows("v_countries"), DataTable.rows("no_pk"), DataTable.rows("derived"), DataTable.rows("events"),
            DataTable.rows("events_2024"));
        DataSelection app = new DataSelection(app(List.of()), tables);
        try (Connection connection = open(source.getUsername(), PASSWORD)) {
            SchemaScripts scripts = SchemaScriptGenerator.generate(request(app.database()), Map.of("source", connection), new CollectingLog());
            assertThatThrownBy(() -> DataRowsGenerator.generate(Engine.POSTGRESQL, List.of(app), scripts, Map.of("source", connection), new CollectingLog()))
                .isInstanceOf(DataRowsException.class)
                .hasMessage("""
                    source.app: the data table v_countries is a view; copy the rows of the tables it reads
                    source.app: the data table no_pk has no primary key, which orders its rows so that the same data always gives the same image
                    source.app: the data table derived is not in the image; include it in the schema selection, or remove it from the data tables
                    source.app: the data table events_2024 is a partition of the data table app.events, which already copies its rows""");
        }
    }

    @Test
    void theSizeGuardFailsBeforeAnyRowIsRead() throws SQLException
    {
        List<DataTable> tables = List.of(DataTable.rows("huge"), new DataTable("countries", null, 1, false));
        DataSelection app = new DataSelection(app(List.of()), tables);
        try (Connection connection = open(source.getUsername(), PASSWORD)) {
            SchemaScripts scripts = SchemaScriptGenerator.generate(request(app.database()), Map.of("source", connection), new CollectingLog());
            assertThatThrownBy(() -> DataRowsGenerator.generate(Engine.POSTGRESQL, List.of(app), scripts, Map.of("source", connection), new CollectingLog()))
                .isInstanceOf(DataRowsException.class)
                .hasMessageStartingWith("source.app: the data table huge has about ")
                .hasMessageEndingWith(" rows, more than 100000. The estimate covers the whole table, so where and maxRows do not lower it. Pick a table under the limit, or insert these rows in the test setup")
                .hasMessageNotContaining("countries");
        }
    }

    @Test
    void moreRowsThanTheCapAndAnEmptyHistoryFail() throws SQLException
    {
        DataSelection app = new DataSelection(app(List.of()), List.of(new DataTable("countries", "code <> 'AT'", 2, false)));
        DataSelection ref = new DataSelection(ref(List.of("empty_history")), List.of(DataTable.history("empty_history")));
        try (Connection connection = open(source.getUsername(), PASSWORD)) {
            SchemaScripts scripts = SchemaScriptGenerator.generate(request(app.database(), ref.database()), Map.of("source", connection), new CollectingLog());
            assertThatThrownBy(() -> DataRowsGenerator.generate(Engine.POSTGRESQL, List.of(app, ref), scripts, Map.of("source", connection), new CollectingLog()))
                .isInstanceOf(DataRowsException.class)
                .hasMessage("""
                    source.app: the data table countries has more than 2 rows that match. Raise maxRows or narrow the where; nothing is truncated
                    source.ref: the history table empty_history is empty, so the tests would run every migration from scratch""");
        }
    }

    @Test
    void rowsThatRowLevelSecurityHidesFailTheRead() throws SQLException
    {
        DatabaseSelection database = new DatabaseSelection("source", "app", List.of("secret"), List.of(), DatabaseSelection.DEFAULT_KINDS, List.of());
        DataSelection app = new DataSelection(database, List.of(DataTable.rows("secret")));
        try (Connection connection = open("reader", "reader-password")) {
            SchemaScripts scripts = SchemaScriptGenerator.generate(request(database), Map.of("source", connection), new CollectingLog());
            assertThatThrownBy(() -> DataRowsGenerator.generate(Engine.POSTGRESQL, List.of(app), scripts, Map.of("source", connection), new CollectingLog()))
                .isInstanceOf(DataRowsException.class)
                .hasMessageStartingWith("source.app: cannot read the rows of secret: ")
                .hasMessageContaining("row-level security");
        }
    }

    @Test
    void theMigrationHistoryIsReadInTheOrderFlywayWroteIt() throws SQLException
    {
        try (Connection connection = open(source.getUsername(), PASSWORD)) {
            assertThat(HistoryReader.read(connection, Engine.POSTGRESQL, "app", "flyway_schema_history", "source.app.flyway_schema_history")).containsExactly(
                new HistoryRow(1, "1", "SQL", 123456789, true),
                new HistoryRow(2, "2", "SQL", -98765432, true));
            assertThatThrownBy(() -> HistoryReader.read(connection, Engine.POSTGRESQL, "app", "no_history", "source.app.no_history"))
                .isInstanceOf(ArchiveException.class)
                .hasMessageStartingWith("Cannot read the migration history source.app.no_history: ");
        }
    }

    private static SchemaScriptRequest request(DatabaseSelection... databases)
    {
        return new SchemaScriptRequest(Engine.POSTGRESQL, List.of(databases), "test", Definers.KEEP);
    }

    private static DatabaseSelection app(List<String> historyTables)
    {
        return new DatabaseSelection("source", "app", List.of("all_types", "*orders", "customers", "notes", "descending", "shares_seq", "events", "base", "parents",
            "children", "audit", "guarded", "mv_*", "countries", "v_countries", "no_pk", "huge", "numbered", "scaled", "coded", "emails", "limits", "labeled"), List.of(), DatabaseSelection.DEFAULT_KINDS,
            historyTables);
    }

    private static DatabaseSelection ref(List<String> historyTables)
    {
        return new DatabaseSelection("source", "ref", List.of("*history"), List.of(), DatabaseSelection.DEFAULT_KINDS, historyTables);
    }

    /** Starts the official image with the scripts in its init directory; the start fails when a script fails. */
    private PostgreSQLContainer load(SchemaScripts scripts, @Nullable String data)
    {
        PostgreSQLContainer target = new PostgreSQLContainer(DockerImageName.parse(image()).asCompatibleSubstituteFor("postgres"));
        target.setWaitStrategy(Wait.forSuccessfulCommand("pg_isready --host=127.0.0.1"));
        target.withTmpFs(Map.of("/var/lib/postgresql", "rw"));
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

    /** Every row of the table as the text of the whole row, generated columns included, ordered by that text. */
    private static List<String> rows(Connection connection, String table) throws SQLException
    {
        List<String> rows = new ArrayList<>();
        try (Statement statement = connection.createStatement(); ResultSet rs = statement.executeQuery("SELECT t::text FROM " + table + " t ORDER BY 1")) {
            while (rs.next()) {
                rows.add(rs.getString(1));
            }
        }
        return rows;
    }

    private Connection open(String user, String password)
    {
        return Connections.open(new ConnectionSpec.Jdbc("source", Engine.POSTGRESQL, source.getJdbcUrl(), user, new Secret(password), Timeouts.DEFAULTS),
            getClass().getClassLoader());
    }

    private Connection owner() throws SQLException
    {
        return DriverManager.getConnection(source.getJdbcUrl(), source.getUsername(), PASSWORD);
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
