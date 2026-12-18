package org.framefork.database.test.image.internal.schema;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import org.framefork.schema.dump.DatabaseObject;
import org.framefork.schema.dump.DefinerMode;
import org.framefork.schema.dump.DependencyRenderMode;
import org.framefork.schema.dump.Event;
import org.framefork.schema.dump.ObjectKind;
import org.framefork.schema.dump.RenderOptions;
import org.framefork.schema.dump.Routine;
import org.framefork.schema.dump.SchemaModel;
import org.framefork.schema.dump.Trigger;
import org.framefork.schema.dump.View;

/** What a MySQL image needs beyond the shared steps: the catalog query, the render options, the accounts and grants, and the privilege warnings. */
final class MySqlScripts
{

    /** The accounts that every image of the official MySQL image has. */
    private static final Set<String> BUILT_IN_ACCOUNTS = Set.of("root@localhost", "mysql.sys@localhost", "mysql.session@localhost", "mysql.infoschema@localhost");

    private MySqlScripts()
    {
    }

    static boolean schemaExists(Connection connection, String database) throws SQLException
    {
        try (PreparedStatement statement = connection.prepareStatement("SELECT 1 FROM information_schema.SCHEMATA WHERE SCHEMA_NAME = ?")) {
            statement.setString(1, database);
            try (ResultSet rs = statement.executeQuery()) {
                return rs.next();
            }
        }
    }

    static List<CatalogRelation> relations(Connection connection, String database) throws SQLException
    {
        List<CatalogRelation> relations = new ArrayList<>();
        try (PreparedStatement statement = connection.prepareStatement(
            "SELECT TABLE_NAME, TABLE_TYPE FROM information_schema.TABLES WHERE TABLE_SCHEMA = ? AND TABLE_TYPE IN ('BASE TABLE', 'VIEW')")) {
            statement.setString(1, database);
            try (ResultSet rs = statement.executeQuery()) {
                while (rs.next()) {
                    relations.add(new CatalogRelation(Objects.requireNonNull(rs.getString(1), "TABLE_NAME"), "VIEW".equals(rs.getString(2)) ? ObjectKind.VIEW : ObjectKind.TABLE));
                }
            }
        }
        return relations;
    }

    /**
     * {@code STATS_SAMPLE_PAGES} is left out, as it is tuning of the production server. {@code AUTO_INCREMENT} counters are left out by default. The
     * dependency mode {@link DependencyRenderMode#FAIL} is a second net behind {@link DependencyCheck}.
     */
    static RenderOptions renderOptions(Definers definers, String credentialsUser)
    {
        RenderOptions.Builder options = RenderOptions.builder()
            .stripTableOptions(Set.of("STATS_SAMPLE_PAGES"))
            .dependencies(DependencyRenderMode.FAIL);
        return switch (definers) {
            case KEEP -> options.definer(DefinerMode.KEEP).build();
            case REWRITE -> options.definer(DefinerMode.REWRITE, credentialsUser + "@%").build();
        };
    }

    /**
     * The statements before the rendered schema.
     *
     * <ul>
     *   <li>{@code log_bin_trust_function_creators}, because the official image runs with the binary log, which refuses a function that is not declared
     *     deterministic or free of writes. The setting is global, so it holds for every later script, and the server forgets it at its next start.</li>
     *   <li>With {@link Definers#KEEP}, each definer account the image does not have, locked, with every privilege on the image's databases. Without the
     *     account, a view that calls a function fails to load, and the other views, routines and triggers fail when a test uses them. {@code IF NOT EXISTS}
     *     keeps an account that a {@code before} file created.</li>
     *   <li>Every privilege on each database for the credentials user. A view with another definer, or rewritten to this user, is checked against these
     *     privileges when it is created, so the grants come before the schema; MySQL accepts a grant on a database that does not exist yet.</li>
     * </ul>
     */
    static String preparation(SchemaModel model, List<DatabaseSelection> databases, String credentialsUser, Definers definers)
    {
        Set<String> imageDatabases = new TreeSet<>();
        databases.forEach(database -> imageDatabases.add(database.schemaName()));

        StringBuilder sql = new StringBuilder();
        sql.append("SET NAMES utf8mb4;\n");
        sql.append("SET GLOBAL log_bin_trust_function_creators = 1;\n");
        if (definers == Definers.KEEP) {
            for (String definer : definerAccounts(model, credentialsUser)) {
                String account = account(definer);
                sql.append("CREATE USER IF NOT EXISTS ").append(account).append(" ACCOUNT LOCK;\n");
                for (String database : imageDatabases) {
                    sql.append("GRANT ALL PRIVILEGES ON ").append(grantDatabase(database)).append(".* TO ").append(account).append(";\n");
                }
            }
        }
        String user = account(credentialsUser + "@%");
        for (String database : imageDatabases) {
            sql.append("GRANT ALL PRIVILEGES ON ").append(grantDatabase(database)).append(".* TO ").append(user).append(";\n");
        }
        return sql.append('\n').toString();
    }

    /** The definers of the model's views, routines, triggers and events, as {@code user@host}, without the image's own accounts. */
    static Set<String> definerAccounts(SchemaModel model, String credentialsUser)
    {
        Set<String> accounts = new TreeSet<>();
        for (DatabaseObject object : model.objects()) {
            String definer = switch (object) {
                case View view -> view.definer();
                case Routine routine -> routine.definer();
                case Trigger trigger -> trigger.definer();
                case Event event -> event.definer();
                default -> null;
            };
            if (definer != null && definer.contains("@") && !BUILT_IN_ACCOUNTS.contains(definer) && !definer.equals(credentialsUser + "@%")) {
                accounts.add(definer);
            }
        }
        return accounts;
    }

    /** {@code user@host} as an account name; the host is what follows the last {@code @}. */
    static String account(String userAtHost)
    {
        int at = userAtHost.lastIndexOf('@');
        return quote(userAtHost.substring(0, at)) + "@" + quote(userAtHost.substring(at + 1));
    }

    /** The database as a {@code GRANT} names it, with its wildcards {@code _} and {@code %} escaped, so the grant covers this database alone. */
    static String grantDatabase(String database)
    {
        return quote(database.replace("\\", "\\\\").replace("_", "\\_").replace("%", "\\%"));
    }

    static String quote(String identifier)
    {
        return "`" + identifier.replace("`", "``") + "`";
    }

    /** What the privileges of a connection's user mean for the image: problems stop the build, warnings do not. */
    record PrivilegeCheck(List<String> problems, List<String> warnings)
    {
    }

    /**
     * Checks the privileges that make MySQL show everything without an error.
     *
     * <ul>
     *   <li>Without {@code SHOW_ROUTINE} or the global {@code SELECT}, MySQL hides the functions and procedures, or shows them without a definition, so the
     *       image would lack them. That is a problem when the kinds of a database hold FUNCTION or PROCEDURE.</li>
     *   <li>Without the global {@code SELECT}, a view loses its edges to the databases the user cannot read: a warning.</li>
     *   <li>A partial revoke takes a global privilege away on one database, so it counts there as missing.</li>
     *   <li>Without {@code TRIGGER} on a database whose triggers the image copies, MySQL leaves the triggers out: a warning.</li>
     * </ul>
     */
    static PrivilegeCheck privileges(Connection connection, String connectionName, List<DatabaseSelection> databases)
    {
        List<String> grants = new ArrayList<>();
        try (Statement statement = connection.createStatement(); ResultSet rs = statement.executeQuery("SHOW GRANTS")) {
            while (rs.next()) {
                grants.add(rs.getString(1));
            }
        } catch (SQLException e) {
            return new PrivilegeCheck(List.of(), List.of("Connection " + connectionName + ": cannot read the privileges of the user, so missing routines, triggers and"
                + " dependencies may go unnoticed: " + e.getMessage()));
        }
        MySqlGrants parsed = MySqlGrants.parse(grants, partialRevokes(connection));
        List<String> problems = new ArrayList<>();
        List<String> withRoutines = databases.stream()
            .filter(database -> database.kinds().contains(ObjectKind.FUNCTION) || database.kinds().contains(ObjectKind.PROCEDURE))
            .map(DatabaseSelection::schemaName)
            .filter(database -> !parsed.hasGlobalOn("SELECT", database))
            .toList();
        if (!withRoutines.isEmpty() && !parsed.hasGlobalGrant("SHOW_ROUTINE")) {
            problems.add("Connection " + connectionName + ": the user has neither the SHOW_ROUTINE privilege nor the global SELECT privilege, so MySQL hides the"
                + " functions and procedures of " + String.join(", ", withRoutines) + " and the image would lack them. Grant the user SHOW_ROUTINE, or leave"
                + " FUNCTION and PROCEDURE out of the kinds");
        }
        List<String> warnings = new ArrayList<>();
        if (!parsed.hasGlobal("SELECT")) {
            warnings.add("Connection " + connectionName + ": cannot confirm that the user has the global SELECT privilege. Without it, MySQL does not show what a view"
                + " reads in a database the user cannot read, so the dependency check cannot find such objects when the image misses them");
        }
        for (DatabaseSelection database : databases) {
            if (database.kinds().contains(ObjectKind.TRIGGER) && !parsed.hasOn("TRIGGER", database.schemaName())) {
                warnings.add("Connection " + connectionName + ": cannot confirm that the user has the TRIGGER privilege on the database " + database.schemaName()
                    + ". Without it, MySQL leaves out the triggers of its tables without an error");
            }
        }
        return new PrivilegeCheck(problems, warnings);
    }

    /** The server's {@code partial_revokes}, or on when it cannot be read, because then a grant's database name never matches more than itself. */
    private static boolean partialRevokes(Connection connection)
    {
        try (Statement statement = connection.createStatement(); ResultSet rs = statement.executeQuery("SELECT @@global.partial_revokes")) {
            return !rs.next() || rs.getInt(1) != 0;
        } catch (SQLException e) {
            return true;
        }
    }
}
