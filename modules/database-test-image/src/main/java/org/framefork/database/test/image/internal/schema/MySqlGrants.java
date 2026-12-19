package org.framefork.database.test.image.internal.schema;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The global privileges that MySQL's {@code SHOW GRANTS} lists for the current user, with the privileges of its active roles, and the partial revokes that
 * take them away on single databases, read the way the server applies them. Database, table, column, routine and proxy grants are ignored. Where this
 * class cannot tell, it does not confirm a privilege, so it may miss one that MySQL would allow, never confirm one that MySQL withholds.
 *
 * <ul>
 *   <li>A {@code REVOKE … ON db.*} line, which only {@code partial_revokes} allows, takes a global privilege away on that database. Its database name is
 *       compared byte for byte: {@code _}, {@code %} and {@code \} are plain characters.</li>
 *   <li>A {@code REVOKE} line that cannot be read may take any privilege away on any database, so then nothing is confirmed where a revoke could apply.</li>
 * </ul>
 */
final class MySqlGrants
{

    /** A database name as {@code SHOW GRANTS} prints it: in backticks, in double quotes with {@code ANSI_QUOTES}, or bare without quoting. */
    private static final String NAME = "(?:`((?:[^`]|``)+)`|\"((?:[^\"]|\"\")+)\"|([^\\s.`\"]+))";

    private static final Pattern GLOBAL_GRANT = Pattern.compile("^GRANT (.+?) ON \\*\\.\\* TO .*$", Pattern.DOTALL);

    private static final Pattern PARTIAL_REVOKE = Pattern.compile("^REVOKE (.+?) ON " + NAME + "\\.\\* FROM .*$", Pattern.DOTALL);

    private final Set<String> global;

    /** Global privileges taken away on a database, by the database name, which a partial revoke compares byte for byte. */
    private final Map<String, Set<String>> revoked;

    private final boolean unreadableRevoke;

    private MySqlGrants(Set<String> global, Map<String, Set<String>> revoked, boolean unreadableRevoke)
    {
        this.global = global;
        this.revoked = revoked;
        this.unreadableRevoke = unreadableRevoke;
    }

    static MySqlGrants parse(List<String> grantStatements)
    {
        Set<String> global = new HashSet<>();
        Map<String, Set<String>> revoked = new HashMap<>();
        boolean unreadableRevoke = false;
        for (String line : grantStatements) {
            String statement = line.strip();
            if (statement.regionMatches(true, 0, "REVOKE ", 0, 7)) {
                Matcher revoke = PARTIAL_REVOKE.matcher(statement);
                if (revoke.matches()) {
                    revoked.computeIfAbsent(name(revoke, 2), name -> new HashSet<>()).addAll(privileges(revoke.group(1)));
                } else {
                    unreadableRevoke = true;
                }
                continue;
            }
            Matcher matcher = GLOBAL_GRANT.matcher(statement);
            if (matcher.matches()) {
                global.addAll(privileges(matcher.group(1)));
            }
        }
        return new MySqlGrants(global, revoked, unreadableRevoke);
    }

    /** The unquoted name of the {@link #NAME} whose first group is {@code first}. */
    private static String name(Matcher matcher, int first)
    {
        String backticks = matcher.group(first);
        if (backticks != null) {
            return backticks.replace("``", "`");
        }
        String doubleQuotes = matcher.group(first + 1);
        if (doubleQuotes != null) {
            return doubleQuotes.replace("\"\"", "\"");
        }
        String bare = matcher.group(first + 2);
        if (bare == null) {
            throw new IllegalStateException("The name has no group in " + matcher.group());
        }
        return bare;
    }

    private static Set<String> privileges(String list)
    {
        Set<String> privileges = new HashSet<>();
        for (String privilege : list.split(",")) {
            String name = privilege.strip().toUpperCase(Locale.ROOT);
            privileges.add(name.equals("ALL") ? "ALL PRIVILEGES" : name);
        }
        return privileges;
    }

    /** Whether a global grant lists the privilege, whatever partial revokes say: for privileges that MySQL cannot revoke partially, such as SHOW_ROUTINE. */
    boolean hasGlobalGrant(String privilege)
    {
        return covers(global, privilege);
    }

    /** Whether the user has the privilege globally, and no partial revoke takes it away on the database. Database grants do not count. */
    boolean hasGlobalOn(String privilege, String database)
    {
        return !unreadableRevoke && covers(global, privilege) && !covers(revoked.getOrDefault(database, Set.of()), privilege);
    }

    private static boolean covers(Set<String> privileges, String privilege)
    {
        return privileges.contains(privilege) || privileges.contains("ALL PRIVILEGES");
    }
}
