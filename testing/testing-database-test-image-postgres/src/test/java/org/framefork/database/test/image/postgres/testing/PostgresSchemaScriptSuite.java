package org.framefork.database.test.image.postgres.testing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.TimeZone;
import java.util.concurrent.ConcurrentLinkedQueue;
import org.framefork.database.test.image.internal.connection.ConnectionSpec;
import org.framefork.database.test.image.internal.connection.Connections;
import org.framefork.database.test.image.internal.connection.Engine;
import org.framefork.database.test.image.internal.connection.Secret;
import org.framefork.database.test.image.internal.connection.Timeouts;
import org.framefork.database.test.image.internal.schema.BuildLog;
import org.framefork.database.test.image.internal.schema.DatabaseSelection;
import org.framefork.database.test.image.internal.schema.Definers;
import org.framefork.database.test.image.internal.schema.SchemaScriptException;
import org.framefork.database.test.image.internal.schema.SchemaScriptGenerator;
import org.framefork.database.test.image.internal.schema.SchemaScriptRequest;
import org.framefork.database.test.image.internal.schema.SchemaScripts;
import org.framefork.schema.dump.ObjectKind;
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
 * Generates the schema scripts of an invented production database and loads them through the official image's entrypoint, as an image build does.
 *
 * <p>The schema {@code app} uses an extension of the schema {@code ext}, has one of its own, a sub-partitioned table, a table that takes its ids from the
 * serial sequence of an excluded table, a trigger, a rule. The schema {@code coll} has a collation of its own, which a column, a domain and a type use. The schemas {@code a} and {@code b} both have a table
 * {@code t}.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
abstract class PostgresSchemaScriptSuite
{

    private static final String PASSWORD = "source-password";

    private PostgreSQLContainer source;

    abstract String image();

    @BeforeAll
    void start() throws SQLException
    {
        source = new PostgreSQLContainer(DockerImageName.parse(image()).asCompatibleSubstituteFor("postgres"));
        source.setWaitStrategy(Wait.forSuccessfulCommand("pg_isready --host=127.0.0.1"));
        source.withTmpFs(Map.of("/var/lib/postgresql", "rw"));
        source.withLabel("purpose", "database-test-image-schema-test");
        source.withDatabaseName("shop");
        source.withPassword(PASSWORD);
        source.withCommand("postgres", "-c", "fsync=off", "-c", "TimeZone=Asia/Tokyo");
        source.start();
        try (Connection owner = DriverManager.getConnection(source.getJdbcUrl(), source.getUsername(), PASSWORD); Statement statement = owner.createStatement()) {
            for (String sql : List.of(
                "CREATE SCHEMA app",
                "CREATE SCHEMA ref",
                "CREATE SCHEMA ext",
                "CREATE SCHEMA unused",
                "CREATE SCHEMA a",
                "CREATE SCHEMA b",
                "CREATE EXTENSION citext SCHEMA ext",
                "CREATE EXTENSION pg_trgm SCHEMA app",
                "CREATE EXTENSION hstore SCHEMA unused",
                "CREATE TYPE app.order_status AS ENUM ('new', 'paid')",
                "CREATE DOMAIN app.positive_amount AS numeric(10,2) CHECK (VALUE > 0)",
                "CREATE TABLE ref.regions (id int PRIMARY KEY, name text NOT NULL)",
                "CREATE TABLE ref.countries (code text PRIMARY KEY)",
                "CREATE TABLE app.customers (id serial PRIMARY KEY, email ext.citext NOT NULL, region_id int REFERENCES ref.regions (id))",
                "CREATE TABLE app.orders (id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY, customer_id int NOT NULL REFERENCES app.customers (id),"
                    + " status app.order_status NOT NULL DEFAULT 'new', amount app.positive_amount NOT NULL, touched_at timestamptz)",
                "CREATE TABLE app.excluded_parent (id serial PRIMARY KEY)",
                "CREATE TABLE app.shares_seq (id int PRIMARY KEY DEFAULT nextval('app.excluded_parent_id_seq'), note text)",
                "CREATE TABLE app.events (id bigint NOT NULL, created timestamptz NOT NULL) PARTITION BY RANGE (created)",
                "CREATE TABLE app.events_2023 PARTITION OF app.events FOR VALUES FROM ('2023-01-01 00:00:00+00') TO ('2024-01-01 00:00:00+00')",
                "CREATE TABLE app.events_2024 PARTITION OF app.events FOR VALUES FROM ('2024-01-01 00:00:00+00') TO ('2025-01-01 00:00:00+00') PARTITION BY RANGE (created)",
                "CREATE TABLE app.events_2024_h1 PARTITION OF app.events_2024 FOR VALUES FROM ('2024-01-01 00:00:00+00') TO ('2024-07-01 00:00:00+00')",
                "CREATE TABLE app.events_2024_h2 PARTITION OF app.events_2024 FOR VALUES FROM ('2024-07-01 00:00:00+00') TO ('2025-01-01 00:00:00+00')",
                "CREATE FUNCTION app.touch() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN NEW.touched_at := now(); RETURN NEW; END $$",
                "CREATE TRIGGER orders_touch BEFORE UPDATE ON app.orders FOR EACH ROW EXECUTE FUNCTION app.touch()",
                "CREATE TABLE app.audit (id int, note text)",
                "CREATE RULE audit_protect AS ON DELETE TO app.audit DO INSTEAD NOTHING",
                "CREATE VIEW app.v_orders AS SELECT o.id, c.email, o.amount FROM app.orders o JOIN app.customers c ON c.id = o.customer_id",
                "CREATE VIEW app.v_regions AS SELECT id, name FROM ref.regions",
                "CREATE MATERIALIZED VIEW app.mv_counts AS SELECT count(*) AS n FROM app.orders",
                "CREATE SCHEMA coll",
                "CREATE COLLATION coll.czech (provider = icu, locale = 'cs-CZ')",
                "CREATE TABLE coll.names (id int PRIMARY KEY, name text COLLATE coll.czech)",
                "CREATE DOMAIN coll.czech_text AS text COLLATE coll.czech",
                "CREATE TYPE coll.czech_pair AS (first text COLLATE coll.czech, second text)",
                "CREATE TABLE a.t (x int)",
                "CREATE TABLE b.t (x int)",
                "CREATE VIEW b.v AS SELECT x FROM b.t")) {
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
    void theImageHoldsPartitionsBorrowedSequencesAndTheExtensionsItUses() throws SQLException
    {
        CollectingLog log = new CollectingLog();
        SchemaScripts scripts;
        try (Connection connection = open()) {
            scripts = SchemaScriptGenerator.generate(request(app("source"), regions("source")), Map.of("source", connection), log);
        }

        assertThat(log.warnings).isEmpty();
        assertThat(log.infos).containsExactly(
            "source.app: excluding events_2023",
            "source.app: 8 tables, 3 views",
            "source.ref: 1 tables, 0 views",
            "source.app: 1 functions, 0 procedures, 1 triggers",
            "source.ref: 0 functions, 0 procedures, 0 triggers");
        assertThat(scripts.schema())
            .startsWith("""
                -- Generated by database-test-image. Do not edit: the next build overwrites this file.
                -- Source: schema app of the connection source
                -- Source: schema ref of the connection source

                """)
            .contains("'2024-01-01 00:00:00+00'")
            .doesNotContain("CREATE TRIGGER", "CREATE RULE", "hstore", "events_2023", "CREATE TABLE app.excluded_parent");
        assertThat(scripts.triggers()).isNotNull().contains("CREATE TRIGGER orders_touch", "CREATE RULE audit_protect").doesNotContain("CREATE TABLE", "CREATE SCHEMA");

        try (PostgreSQLContainer target = load(scripts); Connection test = DriverManager.getConnection(target.getJdbcUrl(), "test", "test");
            Statement statement = test.createStatement()) {
            statement.execute("INSERT INTO ref.regions VALUES (1, 'North')");
            statement.execute("INSERT INTO app.customers (email, region_id) VALUES ('Alice@Example.com', 1)");
            // The citext operators are in the schema ext, which the default search_path does not hold.
            assertThat(single(statement, "SELECT id FROM app.customers WHERE email OPERATOR(ext.=) 'alice@example.com'")).isEqualTo("1");
            statement.execute("INSERT INTO app.orders (customer_id, amount) VALUES (1, 12.50)");
            statement.execute("UPDATE app.orders SET amount = 13");
            assertThat(single(statement, "SELECT touched_at IS NOT NULL FROM app.orders")).isEqualTo("t");
            statement.execute("INSERT INTO app.events VALUES (1, '2024-03-01 00:00:00+00'), (2, '2024-09-01 00:00:00+00')");
            assertThat(single(statement, "SELECT count(*) FROM app.events_2024_h2")).isEqualTo("1");
            assertThatThrownBy(() -> statement.execute("INSERT INTO app.events VALUES (3, '2023-05-01 00:00:00+00')"))
                .hasMessageContaining("no partition of relation \"events\" found for row");
            assertThat(single(statement, "INSERT INTO app.shares_seq (note) VALUES ('x') RETURNING id")).isEqualTo("1");
            assertThat(single(statement, "SELECT email FROM app.v_orders")).isEqualTo("Alice@Example.com");
            assertThat(single(statement, "SELECT name FROM app.v_regions")).isEqualTo("North");
            statement.execute("INSERT INTO app.audit VALUES (1, 'kept')");
            statement.execute("DELETE FROM app.audit");
            assertThat(single(statement, "SELECT count(*) FROM app.audit")).isEqualTo("1");
            assertThat(single(statement, "SELECT string_agg(e.extname || '@' || n.nspname, ',' ORDER BY e.extname) FROM pg_extension e"
                + " JOIN pg_namespace n ON n.oid = e.extnamespace WHERE e.extname <> 'plpgsql'")).isEqualTo("citext@ext,pg_trgm@app");
        }
    }

    @Test
    void twoConnectionsWhoseSchemasHoldTablesOfOneNameKeepEachViewOnItsOwnTable() throws SQLException
    {
        DatabaseSelection a = new DatabaseSelection("a", "a", List.of("t"), List.of(), DatabaseSelection.DEFAULT_KINDS, List.of());
        DatabaseSelection b = new DatabaseSelection("b", "b", List.of("t", "v"), List.of(), DatabaseSelection.DEFAULT_KINDS, List.of());
        SchemaScripts scripts;
        try (Connection first = open(); Connection second = open()) {
            scripts = SchemaScriptGenerator.generate(request(a, b), Map.of("a", first, "b", second), new CollectingLog());
        }

        try (PostgreSQLContainer target = load(scripts); Connection test = DriverManager.getConnection(target.getJdbcUrl(), "test", "test");
            Statement statement = test.createStatement()) {
            statement.execute("INSERT INTO a.t VALUES (1)");
            statement.execute("INSERT INTO b.t VALUES (2)");
            assertThat(single(statement, "SELECT x FROM b.v")).isEqualTo("2");
        }
    }

    @Test
    void oneSchemaFromTwoConnectionsMergesUnlessAnObjectComesFromBoth() throws SQLException
    {
        EnumSet<ObjectKind> tables = EnumSet.of(ObjectKind.TABLE);
        try (Connection first = open(); Connection second = open()) {
            SchemaScripts scripts = SchemaScriptGenerator.generate(request(
                new DatabaseSelection("a", "ref", List.of("regions"), List.of(), tables, List.of()),
                new DatabaseSelection("b", "ref", List.of("countries"), List.of(), tables, List.of())), Map.of("a", first, "b", second), new CollectingLog());
            assertThat(scripts.schema()).containsOnlyOnce("CREATE SCHEMA").contains("ref.regions", "ref.countries");

            assertThatThrownBy(() -> SchemaScriptGenerator.generate(request(
                new DatabaseSelection("a", "ref", List.of("regions"), List.of(), tables, List.of()),
                new DatabaseSelection("b", "ref", List.of("regions"), List.of(), tables, List.of())), Map.of("a", first, "b", second), new CollectingLog()))
                .isInstanceOf(SchemaScriptException.class)
                .hasMessage("The table ref.regions comes from both a.ref and b.ref; an image can hold only one of them");
        }
    }

    @Test
    void aMissingDependencyFailsWithOneLinePerEdge() throws SQLException
    {
        DatabaseSelection selection = new DatabaseSelection("source", "app", List.of("orders", "v_regions"), List.of(), DatabaseSelection.DEFAULT_KINDS, List.of());
        try (Connection connection = open()) {
            assertThatThrownBy(() -> SchemaScriptGenerator.generate(request(selection), Map.of("source", connection), new CollectingLog()))
                .isInstanceOf(SchemaScriptException.class)
                .hasMessageStartingWith("The selected objects need objects that the image would not hold:\n")
                .hasMessageContaining("\napp.orders -> app.customers\n")
                .hasMessageContaining("\napp.v_regions -> ref.regions\n")
                .hasMessageEndingWith("\nInclude the objects on the right in the selection, or exclude the objects on the left.");
        }
    }

    @Test
    void aCollationOutsidePgCatalogWarnsAndLoadsOnlyWhenABeforeFileCreatesIt() throws SQLException
    {
        DatabaseSelection selection = new DatabaseSelection("source", "coll", List.of("names"), List.of(), DatabaseSelection.DEFAULT_KINDS, List.of());
        CollectingLog log = new CollectingLog();
        SchemaScripts scripts;
        try (Connection connection = open()) {
            scripts = SchemaScriptGenerator.generate(request(selection), Map.of("source", connection), log);
        }
        String advice = ", which the image does not create. Create the collation in a before file";
        assertThat(log.warnings).containsExactlyInAnyOrder(
            "coll.names.name uses the collation coll.czech" + advice,
            "The domain coll.czech_text uses the collation coll.czech" + advice,
            "The type coll.czech_pair, attribute first uses the collation coll.czech" + advice);

        assertThatThrownBy(() -> load(scripts, null).close())
            .isInstanceOf(AssertionError.class)
            .hasMessageContaining("collation \"coll.czech\"")
            .hasMessageContaining("does not exist");

        String before = "CREATE SCHEMA coll;\nCREATE COLLATION coll.czech (provider = icu, locale = 'cs-CZ');\n";
        try (PostgreSQLContainer target = load(scripts, before); Connection test = DriverManager.getConnection(target.getJdbcUrl(), "test", "test");
            Statement statement = test.createStatement()) {
            statement.execute("INSERT INTO coll.names VALUES (1, 'chata'), (2, 'hrad'), (3, 'cibule')");
            assertThat(single(statement, "SELECT string_agg(name, ',' ORDER BY name) FROM coll.names")).as("ch sorts after h in Czech").isEqualTo("cibule,hrad,chata");
        }
    }

    @Test
    void theScriptsDoNotDependOnTheJvmTimeZoneOrTheRoleSearchPath() throws SQLException
    {
        SchemaScripts first;
        try (Connection connection = open()) {
            first = SchemaScriptGenerator.generate(request(app("source"), regions("source")), Map.of("source", connection), new CollectingLog());
        }
        TimeZone jvm = TimeZone.getDefault();
        try (Connection owner = DriverManager.getConnection(source.getJdbcUrl(), source.getUsername(), PASSWORD); Statement statement = owner.createStatement()) {
            statement.execute("ALTER ROLE " + source.getUsername() + " SET search_path = app, ext, public");
            TimeZone.setDefault(TimeZone.getTimeZone("Pacific/Auckland"));
            try (Connection connection = open()) {
                SchemaScripts second = SchemaScriptGenerator.generate(request(app("source"), regions("source")), Map.of("source", connection), new CollectingLog());
                assertThat(second.schema()).isEqualTo(first.schema());
                assertThat(second.triggers()).isEqualTo(first.triggers());
            }
        } finally {
            TimeZone.setDefault(jvm);
            try (Connection owner = DriverManager.getConnection(source.getJdbcUrl(), source.getUsername(), PASSWORD); Statement statement = owner.createStatement()) {
                statement.execute("ALTER ROLE " + source.getUsername() + " RESET search_path");
            }
        }
    }

    private static SchemaScriptRequest request(DatabaseSelection... databases)
    {
        return new SchemaScriptRequest(Engine.POSTGRESQL, List.of(databases), "test", Definers.KEEP);
    }

    private static DatabaseSelection app(String connection)
    {
        return new DatabaseSelection(connection, "app", List.of("orders", "customers", "shares_seq", "events", "audit", "v_*", "mv_counts"), List.of("events_2023"),
            DatabaseSelection.DEFAULT_KINDS, List.of());
    }

    private static DatabaseSelection regions(String connection)
    {
        return new DatabaseSelection(connection, "ref", List.of("regions"), List.of(), DatabaseSelection.DEFAULT_KINDS, List.of());
    }

    /** Starts the official image with the scripts in its init directory; the start fails when a script fails. */
    private PostgreSQLContainer load(SchemaScripts scripts)
    {
        return load(scripts, null);
    }

    /** Starts the official image with the scripts in its init directory, after the before file when one is given. */
    private PostgreSQLContainer load(SchemaScripts scripts, @Nullable String before)
    {
        PostgreSQLContainer target = new PostgreSQLContainer(DockerImageName.parse(image()).asCompatibleSubstituteFor("postgres"));
        target.setWaitStrategy(Wait.forSuccessfulCommand("pg_isready --host=127.0.0.1"));
        target.withTmpFs(Map.of("/var/lib/postgresql", "rw"));
        target.withLabel("purpose", "database-test-image-schema-test");
        target.withDatabaseName("shop");
        target.withUsername("test");
        target.withPassword("test");
        if (before != null) {
            target.withCopyToContainer(Transferable.of(before), "/docker-entrypoint-initdb.d/05-before.sql");
        }
        target.withCopyToContainer(Transferable.of(scripts.schema()), "/docker-entrypoint-initdb.d/10-schema.sql");
        String triggers = scripts.triggers();
        if (triggers != null) {
            target.withCopyToContainer(Transferable.of(triggers), "/docker-entrypoint-initdb.d/30-triggers.sql");
        }
        // A container that exits during its start has no logs left to ask for, so they are collected as they come.
        Queue<String> logs = new ConcurrentLinkedQueue<>();
        target.withLogConsumer(frame -> logs.add(frame.getUtf8String()));
        try {
            target.start();
        } catch (RuntimeException e) {
            target.stop();
            throw new AssertionError("The scripts do not load:\n" + String.join("", logs), e);
        }
        return target;
    }

    private Connection open()
    {
        return Connections.open(new ConnectionSpec.Jdbc("source", Engine.POSTGRESQL, source.getJdbcUrl(), source.getUsername(), new Secret(PASSWORD), Timeouts.DEFAULTS),
            getClass().getClassLoader());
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
