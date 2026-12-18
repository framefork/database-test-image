package org.framefork.database.test.image.internal.schema;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * The global and database privileges that MySQL's {@code SHOW GRANTS} lists for the current user, with the privileges of its active roles, read the way
 * the server applies them. Table, column, routine and proxy grants are ignored. Where this class cannot tell, it does not confirm a privilege, so it may
 * miss one that MySQL would allow, never confirm one that MySQL withholds.
 *
 * <ul>
 *   <li>With {@code partial_revokes} on, a {@code REVOKE … ON db.*} line takes a global privilege away on that database, and a database grant does not give
 *       it back. The database name of a grant or a revoke is then compared byte for byte: {@code _}, {@code %} and {@code \} are plain characters.</li>
 *   <li>With {@code partial_revokes} off, {@code _} and {@code %} are wildcards and {@code \} escapes them. MySQL uses only the first database grant that
 *       matches, in an order this class does not rebuild: a grant whose name holds no {@code _}, {@code %} or {@code \} and equals the database decides
 *       alone, and otherwise every matching grant must hold the privilege. An escaped name is no exception: with an active role, MySQL may use a pattern
 *       before it.</li>
 *   <li>A {@code REVOKE} line that cannot be read may take any privilege away on any database, so then nothing is confirmed.</li>
 * </ul>
 */
final class MySqlGrants
{

    /** A database name as {@code SHOW GRANTS} prints it: in backticks, in double quotes with {@code ANSI_QUOTES}, or bare without quoting. */
    private static final String NAME = "(?:`((?:[^`]|``)+)`|\"((?:[^\"]|\"\")+)\"|([^\\s.`\"]+))";

    private static final Pattern GRANT = Pattern.compile("^GRANT (.+?) ON (\\*\\.\\*|" + NAME + "\\.\\*) TO .*$", Pattern.DOTALL);

    private static final Pattern PARTIAL_REVOKE = Pattern.compile("^REVOKE (.+?) ON " + NAME + "\\.\\* FROM .*$", Pattern.DOTALL);

    private final Set<String> global;

    /** Privileges by the database name of their grant, unquoted, as {@code GRANT} reads it. */
    private final Map<String, Set<String>> databases;

    /** Global privileges taken away on a database, by the database name, which a partial revoke compares byte for byte. */
    private final Map<String, Set<String>> revoked;

    private final boolean wildcards;

    private final boolean unreadableRevoke;

    private MySqlGrants(Set<String> global, Map<String, Set<String>> databases, Map<String, Set<String>> revoked, boolean wildcards, boolean unreadableRevoke)
    {
        this.global = global;
        this.databases = databases;
        this.revoked = revoked;
        this.wildcards = wildcards;
        this.unreadableRevoke = unreadableRevoke;
    }

    /**
     * @param partialRevokes the server's {@code partial_revokes}; when it is on, database names in grants are literal. A server whose {@code SHOW GRANTS}
     *     holds a partial revoke has it on, whatever this says.
     */
    static MySqlGrants parse(List<String> grantStatements, boolean partialRevokes)
    {
        Set<String> global = new HashSet<>();
        Map<String, Set<String>> databases = new HashMap<>();
        Map<String, Set<String>> revoked = new HashMap<>();
        boolean revokes = false;
        boolean unreadableRevoke = false;
        for (String line : grantStatements) {
            String statement = line.strip();
            if (statement.regionMatches(true, 0, "REVOKE ", 0, 7)) {
                revokes = true;
                Matcher revoke = PARTIAL_REVOKE.matcher(statement);
                if (revoke.matches()) {
                    revoked.computeIfAbsent(name(revoke, 2), name -> new HashSet<>()).addAll(privileges(revoke.group(1)));
                } else {
                    unreadableRevoke = true;
                }
                continue;
            }
            Matcher matcher = GRANT.matcher(statement);
            if (!matcher.matches()) {
                continue;
            }
            Set<String> privileges = privileges(matcher.group(1));
            if (matcher.group(2).equals("*.*")) {
                global.addAll(privileges);
            } else {
                databases.computeIfAbsent(name(matcher, 3), name -> new HashSet<>()).addAll(privileges);
            }
        }
        return new MySqlGrants(global, databases, revoked, !partialRevokes && !revokes, unreadableRevoke);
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

    /** Whether the user has the privilege globally, and no partial revoke takes it away on any database. */
    boolean hasGlobal(String privilege)
    {
        return !unreadableRevoke && covers(global, privilege) && revoked.values().stream().noneMatch(privileges -> covers(privileges, privilege));
    }

    /** Whether the user has the privilege globally, and no partial revoke takes it away on the database. Database grants do not count. */
    boolean hasGlobalOn(String privilege, String database)
    {
        return !unreadableRevoke && covers(global, privilege) && !revokedOn(privilege, database);
    }

    /** Whether the user has the privilege on the database, globally or by a database grant. */
    boolean hasOn(String privilege, String database)
    {
        if (unreadableRevoke || revokedOn(privilege, database)) {
            return false;
        }
        if (covers(global, privilege)) {
            return true;
        }
        Set<String> exact = exactGrant(database);
        if (exact != null) {
            return covers(exact, privilege);
        }
        if (!wildcards) {
            return false;
        }
        List<Set<String>> matching = new ArrayList<>();
        for (Map.Entry<String, Set<String>> grant : databases.entrySet()) {
            if (matches(grant.getKey(), database)) {
                matching.add(grant.getValue());
            }
        }
        return !matching.isEmpty() && matching.stream().allMatch(privileges -> covers(privileges, privilege));
    }

    private boolean revokedOn(String privilege, String database)
    {
        return covers(revoked.getOrDefault(database, Set.of()), privilege);
    }

    /** The privileges of the database grant that names exactly this database, which MySQL then uses alone, or null when there is none. */
    private @Nullable Set<String> exactGrant(String database)
    {
        if (!wildcards) {
            return databases.get(database);
        }
        for (Map.Entry<String, Set<String>> grant : databases.entrySet()) {
            if (isPlainName(grant.getKey()) && grant.getKey().equals(database)) {
                return grant.getValue();
            }
        }
        return null;
    }

    private static boolean covers(Set<String> privileges, String privilege)
    {
        return privileges.contains(privilege) || privileges.contains("ALL PRIVILEGES");
    }

    /** Whether the name holds no {@code _}, {@code %} or {@code \}, so it matches only itself, and MySQL takes it before any pattern. */
    private static boolean isPlainName(String name)
    {
        return name.indexOf('_') < 0 && name.indexOf('%') < 0 && name.indexOf('\\') < 0;
    }

    /** Whether the database pattern of a grant matches the name, with {@code _} and {@code %} as wildcards. */
    static boolean matches(String pattern, String database)
    {
        StringBuilder regex = new StringBuilder();
        StringBuilder literal = new StringBuilder();
        for (int i = 0; i < pattern.length(); i++) {
            char c = pattern.charAt(i);
            if (c == '\\' && i + 1 < pattern.length()) {
                literal.append(pattern.charAt(++i));
            } else if (c == '_' || c == '%') {
                regex.append(Pattern.quote(literal.toString())).append(c == '_' ? "." : ".*");
                literal.setLength(0);
            } else {
                literal.append(c);
            }
        }
        regex.append(Pattern.quote(literal.toString()));
        return Pattern.compile(regex.toString(), Pattern.DOTALL).matcher(database).matches();
    }
}
