package org.framefork.database.test.image.internal.archive;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * A Flyway version, compared as Flyway compares it: part by part as numbers, so {@code 007} equals {@code 7} and {@code 1.0} equals {@code 1}.
 *
 * @param text the version as Flyway stores it in the history, with {@code _} replaced by {@code .}
 */
public record MigrationVersion(String text, List<BigInteger> parts) implements Comparable<MigrationVersion>
{

    private static final Pattern VERSION = Pattern.compile("\\d+(\\.\\d+)*");

    public MigrationVersion
    {
        parts = List.copyOf(parts);
    }

    /** Returns the version of a text such as {@code 2026.01.31.1200} or {@code 2026_01_31_1200}, or null when Flyway would not take it as a version. */
    public static @Nullable MigrationVersion parse(String version)
    {
        String text = version.replace('_', '.');
        if (!VERSION.matcher(text).matches()) {
            return null;
        }
        List<BigInteger> parts = new ArrayList<>();
        for (String part : text.split("\\.")) {
            parts.add(new BigInteger(part));
        }
        // Trailing zeros do not count, so that equal versions have equal parts.
        while (parts.size() > 1 && parts.getLast().signum() == 0) {
            parts.removeLast();
        }
        return new MigrationVersion(text, parts);
    }

    @Override
    public int compareTo(MigrationVersion other)
    {
        for (int i = 0; i < Math.max(parts.size(), other.parts.size()); i++) {
            BigInteger mine = i < parts.size() ? parts.get(i) : BigInteger.ZERO;
            BigInteger theirs = i < other.parts.size() ? other.parts.get(i) : BigInteger.ZERO;
            int result = mine.compareTo(theirs);
            if (result != 0) {
                return result;
            }
        }
        return 0;
    }

    @Override
    public boolean equals(@Nullable Object other)
    {
        return other instanceof MigrationVersion version && parts.equals(version.parts);
    }

    @Override
    public int hashCode()
    {
        return parts.hashCode();
    }

    @Override
    public String toString()
    {
        return text;
    }
}
