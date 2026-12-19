package org.framefork.database.test.image.mysql.testing;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import org.framefork.database.test.image.internal.connection.ConnectionSpec;
import org.framefork.database.test.image.internal.connection.Connections;
import org.framefork.database.test.image.internal.connection.Engine;
import org.framefork.database.test.image.internal.connection.Secret;
import org.framefork.database.test.image.internal.connection.Timeouts;
import org.framefork.database.test.image.internal.schema.BuildLog;
import org.framefork.database.test.image.internal.schema.DatabaseSelection;
import org.framefork.database.test.image.internal.schema.Definers;
import org.framefork.database.test.image.internal.schema.SchemaScriptGenerator;
import org.framefork.database.test.image.internal.schema.SchemaScriptRequest;
import org.framefork.database.test.image.internal.schema.SchemaScripts;
import org.framefork.schema.dump.ObjectKind;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.testcontainers.mysql.MySQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * The TRIGGER check on a server with {@code partial_revokes}, as managed servers often run: a {@code REVOKE … ON db.*} takes a global privilege away on one
 * database, and a grant's database name is compared byte for byte. Each user below lacks TRIGGER on one database in a way the grants hide; MySQL leaves the
 * triggers out without an error, and the check must warn.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
abstract class MySqlPartialRevokesSuite
{

    private static final String ROOT_PASSWORD = "source-root";

    private static final String PASSWORD = "reader-password";

    private MySQLContainer source;

    abstract String image();

    @BeforeAll
    void start() throws SQLException
    {
        source = new MySQLContainer(DockerImageName.parse(image()).asCompatibleSubstituteFor("mysql"));
        source.withTmpFs(Map.of("/var/lib/mysql", "rw"));
        source.withLabel("purpose", "database-test-image-privilege-test");
        source.withDatabaseName("shop");
        source.withPassword(ROOT_PASSWORD);
        source.withCommand("--partial-revokes=ON");
        source.start();
        try (Connection root = DriverManager.getConnection(source.getJdbcUrl(), "root", ROOT_PASSWORD); Statement statement = root.createStatement()) {
            for (String sql : List.of(
                "CREATE DATABASE a_b",
                "CREATE TABLE shop.orders (id int PRIMARY KEY, total int NOT NULL)",
                "CREATE TRIGGER shop.orders_bi BEFORE INSERT ON shop.orders FOR EACH ROW SET NEW.total = GREATEST(NEW.total, 0)",
                "CREATE TABLE a_b.items (id int PRIMARY KEY, total int NOT NULL)",
                "CREATE TRIGGER a_b.items_bi BEFORE INSERT ON a_b.items FOR EACH ROW SET NEW.total = GREATEST(NEW.total, 0)",
                // Every privilege but TRIGGER on every database, so TRIGGER is the only one in question.
                "CREATE ROLE 'base_reader_role'",
                "GRANT SELECT, SHOW VIEW, SHOW_ROUTINE ON *.* TO 'base_reader_role'",
                // The control: TRIGGER on every database through a default role.
                "CREATE ROLE 'trigger_role'",
                "GRANT TRIGGER ON *.* TO 'trigger_role'",
                "CREATE USER 'full_reader'@'%' IDENTIFIED BY '" + PASSWORD + "' DEFAULT ROLE 'base_reader_role', 'trigger_role'",
                // A default role whose global TRIGGER a partial revoke takes away on shop.
                "CREATE ROLE 'app_reader_role'",
                "GRANT TRIGGER ON *.* TO 'app_reader_role'",
                "REVOKE TRIGGER ON shop.* FROM 'app_reader_role'",
                "CREATE USER 'revoked_reader'@'%' IDENTIFIED BY '" + PASSWORD + "' DEFAULT ROLE 'base_reader_role', 'app_reader_role'",
                // One role revokes on a_b what another role grants there. Often MySQL merges the two into no restriction, and SHOW GRANTS lists neither;
                // for this pair it lists the global grant, the database grant and the revoke, and the revoke wins.
                "CREATE ROLE 'global_role'",
                "GRANT SELECT, TRIGGER, EVENT ON *.* TO 'global_role'",
                "REVOKE TRIGGER ON a_b.* FROM 'global_role'",
                "CREATE ROLE 'a_b_trigger_role'",
                "GRANT TRIGGER ON a_b.* TO 'a_b_trigger_role'",
                "CREATE USER 'two_role_reader'@'%' IDENTIFIED BY '" + PASSWORD + "' DEFAULT ROLE 'global_role', 'a_b_trigger_role'",
                // No pattern with partial revokes: sho% names the database sho%, and a\_b the database a\_b.
                "CREATE USER 'pattern_reader'@'%' IDENTIFIED BY '" + PASSWORD + "' DEFAULT ROLE 'base_reader_role'",
                "GRANT TRIGGER ON `sho%`.* TO 'pattern_reader'@'%'",
                "GRANT TRIGGER ON `a\\_b`.* TO 'pattern_reader'@'%'")) {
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
    void aUserWithTriggerOnEveryDatabaseSeesTheTriggersWithoutAWarning() throws SQLException
    {
        Generated generated = generateAs("full_reader");

        assertThat(generated.scripts().triggers()).contains("orders_bi", "items_bi");
        assertThat(generated.warnings()).isEmpty();
    }

    @Test
    void aPartialRevokeOfARoleHidesTheTriggersOfItsDatabase() throws SQLException
    {
        Generated generated = generateAs("revoked_reader");

        assertThat(generated.scripts().triggers()).contains("items_bi").doesNotContain("orders_bi");
        assertThat(generated.warnings()).containsExactly(warning("shop"), schemaDumpWarning("shop"));
    }

    @Test
    void aPartialRevokeWinsOverADatabaseGrantOfAnotherRole() throws SQLException
    {
        Generated generated = generateAs("two_role_reader");

        assertThat(generated.scripts().triggers()).contains("orders_bi").doesNotContain("items_bi");
        assertThat(generated.warnings()).containsExactly(warning("a_b"), schemaDumpWarning("a_b"));
    }

    @Test
    void aDatabaseGrantWithWildcardCharactersNamesOnlyItself() throws SQLException
    {
        Generated generated = generateAs("pattern_reader");

        assertThat(generated.scripts().triggers()).isNull();
        assertThat(generated.warnings()).containsExactly(warning("shop"), warning("a_b"), schemaDumpWarning("shop"), schemaDumpWarning("a_b"));
    }

    private static String warning(String database)
    {
        return "Connection source: cannot confirm that the user has the TRIGGER privilege on the database " + database + ". Without it, MySQL leaves out the"
            + " triggers of its tables without an error";
    }

    /** schema-dump's own warning for a database whose triggers MySQL hides from the user, every one of them. */
    private static String schemaDumpWarning(String database)
    {
        return "Connection source: SHOW GRANTS lists no TRIGGER privilege on the schema " + database + " for this user, globally, on a matching schema pattern or from"
            + " an active role. MySQL shows a user only the triggers of the tables on which it has the privilege, and says nothing of the others. MySQL showed this"
            + " user 0 triggers in the whole schema, so the model may lack some. Grant the user the privilege on the schema";
    }

    private record Generated(SchemaScripts scripts, List<String> warnings)
    {
    }

    private Generated generateAs(String user) throws SQLException
    {
        List<DatabaseSelection> databases = List.of(
            new DatabaseSelection("source", "shop", List.of("orders"), List.of(), EnumSet.of(ObjectKind.TABLE, ObjectKind.TRIGGER), List.of()),
            new DatabaseSelection("source", "a_b", List.of("items"), List.of(), EnumSet.of(ObjectKind.TABLE, ObjectKind.TRIGGER), List.of()));
        CollectingLog log = new CollectingLog();
        try (Connection connection = Connections.open(new ConnectionSpec.Jdbc("source", Engine.MYSQL, source.getJdbcUrl(), user, new Secret(PASSWORD), Timeouts.DEFAULTS),
            getClass().getClassLoader())) {
            SchemaScripts scripts = SchemaScriptGenerator.generate(new SchemaScriptRequest(Engine.MYSQL, databases, "test", Definers.KEEP), Map.of("source", connection), log);
            return new Generated(scripts, log.warnings);
        }
    }

    private static final class CollectingLog implements BuildLog
    {

        private final List<String> warnings = new ArrayList<>();

        @Override
        public void info(String message)
        {
        }

        @Override
        public void warn(String message)
        {
            warnings.add(message);
        }
    }
}
