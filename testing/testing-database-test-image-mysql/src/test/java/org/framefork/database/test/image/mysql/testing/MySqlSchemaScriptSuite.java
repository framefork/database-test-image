package org.framefork.database.test.image.mysql.testing;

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
import java.util.Set;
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
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.testcontainers.images.builder.Transferable;
import org.testcontainers.mysql.MySQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * Generates the schema scripts of an invented production server and loads them through the official image's entrypoint, as an image build does.
 *
 * <p>The source has two databases. {@code shop} holds a view over a function, a view across into {@code other}, a trigger, a procedure, an event, and
 * objects whose definer accounts the image does not have.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
abstract class MySqlSchemaScriptSuite
{

    private static final String ROOT_PASSWORD = "source-root";

    private MySQLContainer source;

    abstract String image();

    @BeforeAll
    void start() throws SQLException
    {
        source = new MySQLContainer(DockerImageName.parse(image()).asCompatibleSubstituteFor("mysql"));
        source.withTmpFs(Map.of("/var/lib/mysql", "rw"));
        source.withLabel("purpose", "database-test-image-schema-test");
        source.withDatabaseName("shop");
        source.withPassword(ROOT_PASSWORD);
        source.start();
        try (Connection root = root(); Statement statement = root.createStatement()) {
            for (String sql : List.of(
                "SET GLOBAL log_bin_trust_function_creators = 1",
                "CREATE USER 'app'@'%' IDENTIFIED BY 'app-password'",
                "CREATE USER 'report'@'localhost' IDENTIFIED BY 'report-password'",
                "CREATE DATABASE other",
                "GRANT ALL ON shop.* TO 'app'@'%'",
                "GRANT ALL ON other.* TO 'app'@'%'",
                "GRANT ALL ON shop.* TO 'report'@'localhost'",
                "CREATE TABLE other.regions (id int PRIMARY KEY, name varchar(50) NOT NULL)",
                "CREATE TABLE other.unselected (id int PRIMARY KEY)",
                "CREATE TABLE shop.customers (id int PRIMARY KEY, name varchar(100) NOT NULL, region_id int,"
                    + " CONSTRAINT fk_customers_region FOREIGN KEY (region_id) REFERENCES other.regions (id))",
                "CREATE TABLE shop.orders (id bigint AUTO_INCREMENT PRIMARY KEY, customer_id int NOT NULL, amount decimal(10,2) NOT NULL,"
                    + " CONSTRAINT fk_orders_customer FOREIGN KEY (customer_id) REFERENCES shop.customers (id)) STATS_SAMPLE_PAGES=64",
                "CREATE TABLE shop.orders_tmp_1 (id int PRIMARY KEY)",
                "CREATE TABLE shop.orders_backup (id int PRIMARY KEY)",
                "CREATE TABLE shop.audit_log (id int AUTO_INCREMENT PRIMARY KEY, message varchar(200) NOT NULL)",
                "CREATE TABLE shop.flyway_schema_history (installed_rank int PRIMARY KEY, version varchar(50))",
                "INSERT INTO other.regions VALUES (1, 'North')",
                "INSERT INTO shop.customers VALUES (1, 'Alice', 1)",
                "INSERT INTO shop.orders (customer_id, amount) VALUES (1, 10.00), (1, 20.00)",
                // Neither deterministic nor free of writes, which the binary log of the official image refuses without log_bin_trust_function_creators.
                "CREATE DEFINER = 'app'@'%' FUNCTION shop.fmt_amount(value decimal(10,2)) RETURNS varchar(30) NOT DETERMINISTIC RETURN CONCAT(value, ' EUR')",
                "CREATE DEFINER = 'app'@'%' PROCEDURE shop.touch_order(IN order_id bigint) BEGIN UPDATE shop.orders SET amount = amount WHERE id = order_id; END",
                "CREATE DEFINER = 'report'@'localhost' SQL SECURITY DEFINER VIEW shop.v_orders AS"
                    + " SELECT o.id, shop.fmt_amount(o.amount) AS amount, c.name FROM shop.orders o JOIN shop.customers c ON c.id = o.customer_id",
                "CREATE DEFINER = 'app'@'%' SQL SECURITY DEFINER VIEW shop.v_regions AS SELECT r.id, r.name FROM other.regions r",
                "CREATE DEFINER = 'app'@'%' TRIGGER shop.orders_ai AFTER INSERT ON shop.orders FOR EACH ROW"
                    + " INSERT INTO shop.audit_log (message) VALUES (CONCAT('order ', NEW.id))",
                "CREATE DEFINER = 'app'@'%' TRIGGER shop.trg_tmp_x AFTER UPDATE ON shop.orders FOR EACH ROW INSERT INTO shop.audit_log (message) VALUES ('updated')",
                "CREATE DEFINER = 'app'@'%' EVENT shop.cleanup ON SCHEDULE EVERY 1 DAY DO DELETE FROM shop.audit_log",
                "CREATE USER 'reader'@'%' IDENTIFIED BY 'reader-password'",
                "GRANT SELECT, SHOW VIEW ON shop.* TO 'reader'@'%'",
                "CREATE ROLE 'full_reader'",
                "GRANT SELECT, SHOW VIEW, TRIGGER, SHOW_ROUTINE ON *.* TO 'full_reader'",
                "CREATE USER 'role_reader'@'%' IDENTIFIED BY 'reader-password' DEFAULT ROLE 'full_reader'",
                "CREATE USER 'viewless_reader'@'%' IDENTIFIED BY 'reader-password'",
                "GRANT SELECT ON shop.* TO 'viewless_reader'@'%'",
                "GRANT SHOW_ROUTINE ON *.* TO 'viewless_reader'@'%'",
                // MySQL uses only the first database grant that matches: one without wildcards, else the most specific pattern.
                "CREATE USER 'exact_reader'@'%' IDENTIFIED BY 'reader-password'",
                "GRANT SELECT, SHOW VIEW ON shop.* TO 'exact_reader'@'%'",
                "GRANT SELECT, SHOW VIEW, TRIGGER ON `sho%`.* TO 'exact_reader'@'%'",
                "CREATE USER 'nested_pattern_reader'@'%' IDENTIFIED BY 'reader-password'",
                "GRANT SELECT, SHOW VIEW ON `shop%`.* TO 'nested_pattern_reader'@'%'",
                "GRANT SELECT, SHOW VIEW, TRIGGER ON `sh%`.* TO 'nested_pattern_reader'@'%'",
                "CREATE USER 'pattern_reader'@'%' IDENTIFIED BY 'reader-password'",
                "GRANT SELECT, SHOW VIEW, TRIGGER ON `sho%`.* TO 'pattern_reader'@'%'",
                // An escaped name does not decide alone: with any active role, even one about another database, MySQL uses the pattern my% first.
                "CREATE DATABASE my_db",
                "CREATE TABLE my_db.items (id int PRIMARY KEY, total int NOT NULL)",
                "CREATE TRIGGER my_db.items_bi BEFORE INSERT ON my_db.items FOR EACH ROW SET NEW.total = GREATEST(NEW.total, 0)",
                "CREATE ROLE 'unrelated_role'",
                // Also lets the user open the connection, whose URL names the database shop.
                "GRANT SELECT ON shop.* TO 'unrelated_role'",
                "CREATE USER 'escaped_reader'@'%' IDENTIFIED BY 'reader-password' DEFAULT ROLE 'unrelated_role'",
                "GRANT SELECT, SHOW VIEW, TRIGGER ON `my\\_db`.* TO 'escaped_reader'@'%'",
                "GRANT SELECT, SHOW VIEW ON `my%`.* TO 'escaped_reader'@'%'")) {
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
    void keepsTheDefinersAndTheTestUserCanUseEveryObject() throws SQLException
    {
        CollectingLog log = new CollectingLog();
        SchemaScripts scripts;
        try (Connection connection = open("root", ROOT_PASSWORD)) {
            scripts = SchemaScriptGenerator.generate(request(Definers.KEEP, shopWithHistory("source"), regions("source")), Map.of("source", connection), log);
        }

        assertThat(log.warnings).isEmpty();
        assertThat(log.infos).containsExactly(
            "source.shop: excluding orders_backup",
            "source.shop: excluding orders_tmp_1",
            "source.shop: 4 tables, 2 views",
            "source.other: 1 tables, 0 views",
            "source.shop: excluding trigger trg_tmp_x",
            "source.shop: 1 functions, 1 procedures, 1 triggers",
            "source.other: 0 functions, 0 procedures, 0 triggers");
        assertThat(scripts.schema())
            .startsWith("""
                -- Generated by database-test-image. Do not edit: the next build overwrites this file.
                -- Source: database shop of the connection source
                -- Source: database other of the connection source

                SET NAMES utf8mb4;
                SET GLOBAL log_bin_trust_function_creators = 1;
                CREATE USER IF NOT EXISTS `app`@`%` ACCOUNT LOCK;
                GRANT ALL PRIVILEGES ON `other`.* TO `app`@`%`;
                GRANT ALL PRIVILEGES ON `shop`.* TO `app`@`%`;
                CREATE USER IF NOT EXISTS `report`@`localhost` ACCOUNT LOCK;
                GRANT ALL PRIVILEGES ON `other`.* TO `report`@`localhost`;
                GRANT ALL PRIVILEGES ON `shop`.* TO `report`@`localhost`;
                GRANT ALL PRIVILEGES ON `other`.* TO `test`@`%`;
                GRANT ALL PRIVILEGES ON `shop`.* TO `test`@`%`;
                """)
            .contains("CREATE TABLE `shop`.`orders`", "CREATE TABLE `shop`.`flyway_schema_history`", "fmt_amount", "touch_order", "DEFINER=`report`@`localhost`")
            .doesNotContain("STATS_SAMPLE_PAGES", "AUTO_INCREMENT=", "orders_tmp_1", "orders_backup", "unselected", "TRIGGER", "cleanup");
        assertThat(scripts.triggers()).isNotNull().contains("orders_ai").doesNotContain("CREATE TABLE", "CREATE DATABASE", "trg_tmp_x");

        try (MySQLContainer target = load(scripts); Connection test = DriverManager.getConnection(target.getJdbcUrl(), "test", "test");
            Statement statement = test.createStatement()) {
            statement.execute("INSERT INTO other.regions VALUES (7, 'South')");
            statement.execute("INSERT INTO shop.customers VALUES (7, 'Bob', 7)");
            statement.execute("INSERT INTO shop.orders (customer_id, amount) VALUES (7, 12.50)");
            statement.execute("CALL shop.touch_order(1)");
            assertThat(single(statement, "SELECT message FROM shop.audit_log")).isEqualTo("order 1");
            assertThat(single(statement, "SELECT amount FROM shop.v_orders")).isEqualTo("12.50 EUR");
            assertThat(single(statement, "SELECT name FROM shop.v_regions")).isEqualTo("South");
            assertThat(single(statement, "SELECT shop.fmt_amount(1)")).isEqualTo("1.00 EUR");
            assertThat(single(statement, "SELECT DEFINER FROM information_schema.VIEWS WHERE TABLE_NAME = 'v_orders'")).isEqualTo("report@localhost");
            try (Connection root = DriverManager.getConnection(target.getJdbcUrl(), "root", "test"); Statement rootStatement = root.createStatement()) {
                assertThat(single(rootStatement, "SELECT GROUP_CONCAT(CONCAT(user, '@', host, ':', account_locked) ORDER BY user) FROM mysql.user WHERE user IN ('app', 'report')"))
                    .isEqualTo("app@%:Y,report@localhost:Y");
                assertThat(single(rootStatement, "SELECT COUNT(*) FROM information_schema.EVENTS")).isEqualTo("0");
            }
        }
    }

    @Test
    void rewritesTheDefinersOverTwoConnections() throws SQLException
    {
        CollectingLog log = new CollectingLog();
        SchemaScripts scripts;
        try (Connection a = open("root", ROOT_PASSWORD); Connection b = open("root", ROOT_PASSWORD)) {
            scripts = SchemaScriptGenerator.generate(request(Definers.REWRITE, shopWithHistory("a"), regions("b")), Map.of("a", a, "b", b), log);
        }

        assertThat(log.warnings).isEmpty();
        assertThat(scripts.schema())
            .contains("-- Source: database shop of the connection a\n-- Source: database other of the connection b\n")
            .doesNotContain("CREATE USER", "`app`@", "`report`@")
            .contains("DEFINER=`test`@`%`");
        assertThat(scripts.triggers()).contains("DEFINER=`test`@`%`");

        try (MySQLContainer target = load(scripts); Connection test = DriverManager.getConnection(target.getJdbcUrl(), "test", "test");
            Statement statement = test.createStatement()) {
            statement.execute("INSERT INTO other.regions VALUES (7, 'South')");
            statement.execute("INSERT INTO shop.customers VALUES (7, 'Bob', 7)");
            statement.execute("INSERT INTO shop.orders (customer_id, amount) VALUES (7, 12.50)");
            assertThat(single(statement, "SELECT message FROM shop.audit_log")).isEqualTo("order 1");
            assertThat(single(statement, "SELECT amount FROM shop.v_orders")).isEqualTo("12.50 EUR");
            assertThat(single(statement, "SELECT name FROM shop.v_regions")).isEqualTo("South");
            assertThat(single(statement, "SELECT DEFINER FROM information_schema.ROUTINES WHERE ROUTINE_NAME = 'fmt_amount'")).isEqualTo("test@%");
        }
    }

    @Test
    void twoRunsGiveIdenticalScripts() throws SQLException
    {
        try (Connection first = open("root", ROOT_PASSWORD); Connection second = open("root", ROOT_PASSWORD)) {
            SchemaScripts a = SchemaScriptGenerator.generate(request(Definers.KEEP, shopWithHistory("source"), regions("source")), Map.of("source", first), new CollectingLog());
            SchemaScripts b = SchemaScriptGenerator.generate(request(Definers.KEEP, shopWithHistory("source"), regions("source")), Map.of("source", second), new CollectingLog());

            assertThat(b.schema()).isEqualTo(a.schema());
            assertThat(b.triggers()).isEqualTo(a.triggers());
        }
    }

    @Test
    void aMissingDependencyFailsWithOneLinePerEdge() throws SQLException
    {
        DatabaseSelection shop = new DatabaseSelection("source", "shop", List.of("orders", "v_*"), List.of("fmt_*"), DatabaseSelection.DEFAULT_KINDS, List.of());
        try (Connection connection = open("root", ROOT_PASSWORD)) {
            assertThatThrownBy(() -> SchemaScriptGenerator.generate(request(Definers.KEEP, shop), Map.of("source", connection), new CollectingLog()))
                .isInstanceOf(SchemaScriptException.class)
                .hasMessage("""
                    The selected objects need objects that the image would not hold:
                    shop.v_orders -> shop.customers
                    shop.v_orders -> shop.fmt_amount
                    shop.v_regions -> other.regions
                    Include the objects on the right in the selection, or exclude the objects on the left.""");
        }
    }

    @Test
    void aForeignKeyToATableOutsideTheImageIsAWarning() throws SQLException
    {
        CollectingLog log = new CollectingLog();
        DatabaseSelection shop = new DatabaseSelection("source", "shop", List.of("customers"), List.of(), DatabaseSelection.DEFAULT_KINDS, List.of());
        try (Connection connection = open("root", ROOT_PASSWORD)) {
            SchemaScriptGenerator.generate(request(Definers.KEEP, shop), Map.of("source", connection), log);
        }

        assertThat(log.warnings).containsExactly("shop.customers: the foreign key fk_customers_region references other.regions, which the image does not hold."
            + " The image builds, but inserting a row whose key columns are not null fails");
    }

    @Test
    void everySelectionProblemOfEveryDatabaseIsReportedTogether() throws SQLException
    {
        DatabaseSelection shop = new DatabaseSelection("source", "shop", List.of("orders", "missing", "nothing_*"), List.of(), DatabaseSelection.DEFAULT_KINDS,
            List.of("schema_version"));
        DatabaseSelection absent = new DatabaseSelection("source", "absent", List.of("*"), List.of(), DatabaseSelection.DEFAULT_KINDS, List.of());
        try (Connection connection = open("root", ROOT_PASSWORD)) {
            assertThatThrownBy(() -> SchemaScriptGenerator.generate(request(Definers.KEEP, shop, absent), Map.of("source", connection), new CollectingLog()))
                .isInstanceOf(SchemaScriptException.class)
                .hasMessage("""
                    Pattern 'missing' matches no table or view in source.shop
                    Pattern 'nothing_*' matches no table or view in source.shop
                    The history table schema_version does not exist in source.shop
                    The database absent does not exist on the connection source, or its user cannot see it""");
        }
    }

    @Test
    void anExcludeDropsATriggerByItsOwnName() throws SQLException
    {
        CollectingLog log = new CollectingLog();
        DatabaseSelection shop = new DatabaseSelection("source", "shop", List.of("orders", "customers", "audit_log"), List.of("trg_tmp_*"), DatabaseSelection.DEFAULT_KINDS,
            List.of());
        try (Connection connection = open("root", ROOT_PASSWORD)) {
            SchemaScripts scripts = SchemaScriptGenerator.generate(request(Definers.KEEP, shop), Map.of("source", connection), log);

            assertThat(scripts.triggers()).contains("orders_ai").doesNotContain("trg_tmp_x");
            assertThat(log.infos).contains("source.shop: excluding trigger trg_tmp_x");
        }
    }

    @Test
    void twoDatabasesOfOneNameFromTwoConnectionsFail() throws SQLException
    {
        DatabaseSelection first = new DatabaseSelection("a", "shop", List.of("orders"), List.of(), DatabaseSelection.DEFAULT_KINDS, List.of());
        DatabaseSelection second = new DatabaseSelection("b", "shop", List.of("customers"), List.of(), DatabaseSelection.DEFAULT_KINDS, List.of());
        try (Connection a = open("root", ROOT_PASSWORD); Connection b = open("root", ROOT_PASSWORD)) {
            assertThatThrownBy(() -> SchemaScriptGenerator.generate(request(Definers.KEEP, first, second), Map.of("a", a, "b", b), new CollectingLog()))
                .isInstanceOf(SchemaScriptException.class)
                .hasMessage("a.shop and b.shop both name the database shop. The image keeps the production names and cannot rename a database, so it can hold only one"
                    + " of them");
        }
    }

    /** The rows of a data table are ordered by the primary key that MySQL generated, so the image keeps it even from a session that hides it. */
    @Test
    void keepsAGeneratedInvisiblePrimaryKeyThatTheSessionHides() throws SQLException
    {
        try (Connection root = root(); Statement statement = root.createStatement()) {
            statement.execute("CREATE DATABASE gipk");
            statement.execute("SET SESSION sql_generate_invisible_primary_key = ON");
            statement.execute("CREATE TABLE gipk.notes (note varchar(20))");
        }
        DatabaseSelection gipk = new DatabaseSelection("source", "gipk", List.of("notes"), List.of(), EnumSet.of(ObjectKind.TABLE), List.of());
        try (Connection connection = open("root", ROOT_PASSWORD)) {
            try (Statement statement = connection.createStatement()) {
                statement.execute("SET SESSION show_gipk_in_create_table_and_information_schema = OFF");
            }
            SchemaScripts scripts = SchemaScriptGenerator.generate(request(Definers.KEEP, gipk), Map.of("source", connection), new CollectingLog());

            assertThat(scripts.schema()).contains("`my_row_id` bigint unsigned NOT NULL AUTO_INCREMENT", "PRIMARY KEY (`my_row_id`)");
        }
    }

    @Test
    void theKindsDecideAboutEventsAndTriggers() throws SQLException
    {
        DatabaseSelection withEvents = new DatabaseSelection("source", "shop", List.of("orders", "customers", "audit_log"), List.of("v_*"),
            EnumSet.of(ObjectKind.TABLE, ObjectKind.EVENT), List.of());
        try (Connection connection = open("root", ROOT_PASSWORD)) {
            SchemaScripts scripts = SchemaScriptGenerator.generate(request(Definers.KEEP, withEvents), Map.of("source", connection), new CollectingLog());

            assertThat(scripts.schema()).contains("EVENT `shop`.`cleanup`").doesNotContain("fmt_amount");
            assertThat(scripts.triggers()).isNull();
        }
    }

    @Test
    void warnsWhenTheUserMayNotSeeTriggersOrOtherDatabases() throws SQLException
    {
        // Without routines, which this user may not read.
        DatabaseSelection shop = new DatabaseSelection("source", "shop", List.of("audit_log"), List.of(), EnumSet.of(ObjectKind.TABLE, ObjectKind.TRIGGER), List.of());
        CollectingLog restricted = new CollectingLog();
        try (Connection connection = open("reader", "reader-password")) {
            SchemaScriptGenerator.generate(request(Definers.KEEP, shop), Map.of("source", connection), restricted);
        }
        CollectingLog throughRole = new CollectingLog();
        try (Connection connection = open("role_reader", "reader-password")) {
            SchemaScriptGenerator.generate(request(Definers.KEEP, shop), Map.of("source", connection), throughRole);
        }

        assertThat(restricted.warnings).containsExactly(
            "Connection source: cannot confirm that the user has the global SELECT privilege. Without it, MySQL does not show what a view reads in a database the user"
                + " cannot read, so the dependency check cannot find such objects when the image misses them",
            "Connection source: cannot confirm that the user has the TRIGGER privilege on the database shop. Without it, MySQL leaves out the triggers of its tables"
                + " without an error",
            "Connection source: SHOW GRANTS lists no TRIGGER privilege on the schema shop for this user, globally, on a matching schema pattern or from an active role."
                + " MySQL shows a user only the triggers of the tables on which it has the privilege, and says nothing of the others. MySQL showed this user 0 triggers"
                + " in the whole schema, so the model may lack some. Grant the user the privilege on the schema");
        assertThat(throughRole.warnings).isEmpty();
    }

    /**
     * A database grant without wildcards hides a pattern that also matches, and a more specific pattern hides a broader one, so MySQL hides the triggers of
     * {@code shop} from both users. A pattern alone still confirms the privilege.
     */
    @Test
    void onlyTheFirstMatchingDatabaseGrantCounts() throws SQLException
    {
        String warning = "Connection source: cannot confirm that the user has the TRIGGER privilege on the database shop. Without it, MySQL leaves out the triggers"
            + " of its tables without an error";
        for (String user : List.of("exact_reader", "nested_pattern_reader")) {
            Generated generated = generateAs(user);

            assertThat(generated.scripts().triggers()).as(user).isNull();
            assertThat(generated.warnings()).as(user).contains(warning);
        }
        Generated pattern = generateAs("pattern_reader");

        assertThat(pattern.scripts().triggers()).contains("orders_ai");
        assertThat(pattern.warnings()).doesNotContain(warning);
    }

    @Test
    void aGrantWithAnEscapedNameDoesNotDecideAloneForAUserWithARole() throws SQLException
    {
        DatabaseSelection myDb = new DatabaseSelection("source", "my_db", List.of("items"), List.of(), EnumSet.of(ObjectKind.TABLE, ObjectKind.TRIGGER), List.of());
        CollectingLog log = new CollectingLog();
        SchemaScripts scripts;
        try (Connection connection = open("escaped_reader", "reader-password")) {
            scripts = SchemaScriptGenerator.generate(request(Definers.KEEP, myDb), Map.of("source", connection), log);
        }

        assertThat(scripts.triggers()).isNull();
        assertThat(log.warnings).contains("Connection source: cannot confirm that the user has the TRIGGER privilege on the database my_db. Without it, MySQL leaves"
            + " out the triggers of its tables without an error");
    }

    private record Generated(SchemaScripts scripts, List<String> warnings)
    {
    }

    /** Orders, with its triggers, and the tables they need; read without routines, which these users may not read. */
    private Generated generateAs(String user) throws SQLException
    {
        DatabaseSelection shop = new DatabaseSelection("source", "shop", List.of("orders", "customers", "audit_log"), List.of(),
            EnumSet.of(ObjectKind.TABLE, ObjectKind.TRIGGER), List.of());
        CollectingLog log = new CollectingLog();
        try (Connection connection = open(user, "reader-password")) {
            return new Generated(SchemaScriptGenerator.generate(request(Definers.KEEP, shop), Map.of("source", connection), log), log.warnings);
        }
    }

    /** A reader with SELECT and SHOW VIEW only sees no routines; without a check, the image would lack them without an error. */
    @Test
    void aReaderWhoCannotSeeRoutinesFailsWhenTheKindsHoldThem() throws SQLException
    {
        DatabaseSelection shop = new DatabaseSelection("source", "shop", List.of("orders", "customers", "audit_log"), List.of(), DatabaseSelection.DEFAULT_KINDS, List.of());
        try (Connection connection = open("reader", "reader-password")) {
            assertThatThrownBy(() -> SchemaScriptGenerator.generate(request(Definers.KEEP, shop), Map.of("source", connection), new CollectingLog()))
                .isInstanceOf(SchemaScriptException.class)
                .hasMessage("Connection source: the user has neither the SHOW_ROUTINE privilege nor the global SELECT privilege, so MySQL hides the functions and"
                    + " procedures of shop and the image would lack them. Grant the user SHOW_ROUTINE, or leave FUNCTION and PROCEDURE out of the kinds");
        }
    }

    /** schema-dump advises an option for unreadable definitions that this library does not have; the message names the ways out it has. */
    @Test
    void anUnreadableViewNamesTheWaysOutOfTheConfiguration() throws SQLException
    {
        DatabaseSelection shop = new DatabaseSelection("source", "shop", List.of("orders", "customers", "v_orders"), List.of(),
            EnumSet.of(ObjectKind.TABLE, ObjectKind.VIEW), List.of());
        try (Connection connection = open("viewless_reader", "reader-password")) {
            assertThatThrownBy(() -> SchemaScriptGenerator.generate(request(Definers.KEEP, shop), Map.of("source", connection), new CollectingLog()))
                .isInstanceOf(SchemaScriptException.class)
                .hasMessageContaining("the view shop.v_orders (SHOW VIEW)")
                .hasMessageEndingWith(". Grant the user the privileges in parentheses, or leave the objects out of the image with the excludes or the kinds")
                .hasMessageNotContaining("unreadable definitions mode");
        }
    }

    private static SchemaScriptRequest request(Definers definers, DatabaseSelection... databases)
    {
        return new SchemaScriptRequest(Engine.MYSQL, List.of(databases), "test", definers);
    }

    private static DatabaseSelection shopWithHistory(String connection)
    {
        return new DatabaseSelection(connection, "shop", List.of("orders*", "customers", "audit_log", "v_*"), List.of("*_tmp_*", "*_backup"),
            DatabaseSelection.DEFAULT_KINDS, List.of("flyway_schema_history"));
    }

    private static DatabaseSelection regions(String connection)
    {
        return new DatabaseSelection(connection, "other", List.of("regions"), List.of(), Set.copyOf(DatabaseSelection.DEFAULT_KINDS), List.of());
    }

    /** Starts the official image with the scripts in its init directory; the start fails when a script fails. */
    private MySQLContainer load(SchemaScripts scripts)
    {
        MySQLContainer target = new MySQLContainer(DockerImageName.parse(image()).asCompatibleSubstituteFor("mysql"));
        target.withTmpFs(Map.of("/var/lib/mysql", "rw"));
        target.withLabel("purpose", "database-test-image-schema-test");
        target.withDatabaseName("shop");
        target.withUsername("test");
        target.withPassword("test");
        target.withCopyToContainer(Transferable.of(scripts.schema()), "/docker-entrypoint-initdb.d/10-schema.sql");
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

    private Connection open(String user, String password)
    {
        return Connections.open(new ConnectionSpec.Jdbc("source", Engine.MYSQL, source.getJdbcUrl(), user, new Secret(password), Timeouts.DEFAULTS),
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
