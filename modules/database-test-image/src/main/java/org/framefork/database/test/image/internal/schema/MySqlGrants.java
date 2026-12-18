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
 * The global and database privileges that MySQL's {@code SHOW GRANTS} lists for the current user, with the privileges of its active roles. Table, column,
 * routine and proxy grants are ignored, so the result can miss a privilege, never invent one.
 */
final class MySqlGrants
{

    private static final Pattern GRANT = Pattern.compile("^GRANT (.+?) ON (\\*\\.\\*|`((?:[^`]|``)+)`\\.\\*) TO .*$", Pattern.DOTALL);

    private final Set<String> global;

    /** Privileges by the database pattern of their grant, as {@code GRANT} reads it: {@code _} and {@code %} are wildcards and {@code \} escapes them. */
    private final Map<String, Set<String>> databases;

    private MySqlGrants(Set<String> global, Map<String, Set<String>> databases)
    {
        this.global = global;
        this.databases = databases;
    }

    static MySqlGrants parse(List<String> grantStatements)
    {
        Set<String> global = new HashSet<>();
        Map<String, Set<String>> databases = new HashMap<>();
        for (String statement : grantStatements) {
            Matcher matcher = GRANT.matcher(statement.strip());
            if (!matcher.matches()) {
                continue;
            }
            Set<String> privileges = privileges(matcher.group(1));
            String database = matcher.group(3);
            if (database == null) {
                global.addAll(privileges);
            } else {
                databases.computeIfAbsent(database.replace("``", "`"), name -> new HashSet<>()).addAll(privileges);
            }
        }
        return new MySqlGrants(global, databases);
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

    boolean hasGlobal(String privilege)
    {
        return global.contains(privilege) || global.contains("ALL PRIVILEGES");
    }

    /** Whether the user has the privilege on the database, globally or by a database grant. */
    boolean hasOn(String privilege, String database)
    {
        if (hasGlobal(privilege)) {
            return true;
        }
        for (Map.Entry<String, Set<String>> grant : databases.entrySet()) {
            if ((grant.getValue().contains(privilege) || grant.getValue().contains("ALL PRIVILEGES")) && matches(grant.getKey(), database)) {
                return true;
            }
        }
        return false;
    }

    /** Whether the database pattern of a grant matches the name. */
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
