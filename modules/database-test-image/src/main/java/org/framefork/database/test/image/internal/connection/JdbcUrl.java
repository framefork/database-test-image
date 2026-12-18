package org.framefork.database.test.image.internal.connection;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Checks a plain JDBC URL and gives a form of it that is safe to print.
 *
 * <p>The URL may carry neither credentials nor a parameter that would undo a pinned setting. Credentials in a URL end up in messages and in the
 * configuration cache, and both drivers let a URL parameter win over the properties this library passes. MySQL also reads parameters inside the host part,
 * as in {@code (host=db,user=reader)} or {@code address=(host=db)(password=…)}, so every {@code key=value} pair of the URL counts, not only the query.
 * Keys are compared without case, so a refusal never depends on how a driver treats case.
 */
final class JdbcUrl
{

    /** Parameters that would undo a timeout, the time zone, the read-only session or the single connection attempt that {@link Connections} pins. */
    private static final Set<String> PINNED = Set.of(
        "connecttimeout",
        "sockettimeout",
        "logintimeout",
        "connectiontimezone",
        "servertimezone",
        "autoreconnect",
        "autoreconnectforpools",
        "readonlymode",
        "options",
        // Loads bundles of MySQL driver settings, enableQueryTimeouts among them.
        "useconfigs");

    /** Shortest tail of the query that {@link #redact} hides when a driver quotes only the end of the URL, as MySQL's parser does. */
    private static final int SHORTEST_QUOTED_TAIL = 8;

    /** A key of a {@code key=value} pair: after the start of the query, a separator of pairs, or an opening parenthesis of MySQL's host forms. */
    private static final Pattern KEY = Pattern.compile("[?&;,(]\\s*([^=?&;,()\\s]+)\\s*=");

    private static final String HIDDEN = "****";

    private JdbcUrl()
    {
    }

    /** Returns one line per problem of the URL. No line holds any part of the URL beyond the names of refused parameters. */
    static List<String> problems(String name, Engine engine, String url)
    {
        String prefix = "Connection " + name + ": ";
        if (!url.startsWith(engine.urlPrefix())) {
            return List.of(prefix + "a " + engine.displayName() + " connection needs a URL that starts with " + engine.urlPrefix());
        }
        List<String> problems = new ArrayList<>();
        if (base(url).contains("@")) {
            problems.add(prefix + "the URL holds a user name or password before @; set username and password on the connection instead");
        }
        Set<String> credentials = new LinkedHashSet<>();
        Set<String> pinned = new LinkedHashSet<>();
        Matcher key = KEY.matcher(url);
        while (key.find()) {
            String found = key.group(1);
            String normalized = found.toLowerCase(Locale.ROOT);
            if (found.contains("%")) {
                problems.add(prefix + "the URL holds a parameter name with percent-encoding, which this library cannot check; write the name as plain text");
            } else if (normalized.equals("user") || normalized.contains("password")) {
                credentials.add(found);
            } else if (PINNED.contains(normalized)) {
                pinned.add(found);
            }
        }
        if (!credentials.isEmpty()) {
            problems.add(prefix + "the URL holds the parameters " + String.join(", ", credentials) + ", and a URL may hold no password;"
                + " set username and password on the connection instead");
        }
        if (!pinned.isEmpty()) {
            problems.add(prefix + "the URL holds the parameters " + String.join(", ", pinned) + ", which would change the timeouts, the read-only session"
                + " or the driver settings that this library sets; remove them, and set the timeouts on the connection");
        }
        return List.copyOf(new LinkedHashSet<>(problems));
    }

    /**
     * Returns the URL without its query, and without its host part when that holds a {@code @} or a {@code key=value} pair. A message or a
     * {@code toString()} prints this form only.
     */
    static String redacted(String url)
    {
        int query = url.indexOf('?');
        String base = base(url);
        if (base.contains("@") || base.contains("=")) {
            int slashes = base.indexOf("//");
            int path = slashes < 0 ? -1 : base.indexOf('/', slashes + 2);
            String scheme = slashes < 0 ? base.substring(0, Math.max(0, base.lastIndexOf(':') + 1)) : base.substring(0, slashes + 2);
            String database = path < 0 ? "" : base.substring(path);
            base = scheme + HIDDEN + (database.contains("@") || database.contains("=") ? "/" + HIDDEN : database);
        }
        return query < 0 ? base : base + "?" + HIDDEN;
    }

    /** Replaces the URL, its query, and any tail of the query of at least eight characters in a text that a driver wrote. */
    static String redact(String text, String url)
    {
        String result = text.replace(url, redacted(url));
        int query = url.indexOf('?');
        if (query < 0) {
            return result;
        }
        String parameters = url.substring(query + 1);
        for (int start = 0; start <= parameters.length() - SHORTEST_QUOTED_TAIL; start++) {
            result = result.replace(parameters.substring(start), HIDDEN);
        }
        return result;
    }

    private static String base(String url)
    {
        int query = url.indexOf('?');
        return query < 0 ? url : url.substring(0, query);
    }
}
