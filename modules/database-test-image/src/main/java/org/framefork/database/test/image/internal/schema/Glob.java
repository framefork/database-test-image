package org.framefork.database.test.image.internal.schema;

import java.util.regex.Pattern;

/**
 * A name pattern of the selection: {@code *} matches any run of characters, {@code ?} one character, and {@code [...]} one character of the set, or of its
 * complement with a leading {@code !}. It matches the whole name, case-sensitively. A pattern without any of {@code *}, {@code ?} and {@code [} is a literal,
 * and a {@code [} without its closing {@code ]} stands for itself.
 */
record Glob(String pattern, Pattern regex)
{

    static Glob of(String pattern)
    {
        return new Glob(pattern, Pattern.compile(regex(pattern)));
    }

    static boolean isLiteral(String pattern)
    {
        return pattern.chars().noneMatch(c -> c == '*' || c == '?' || c == '[');
    }

    boolean literal()
    {
        return isLiteral(pattern);
    }

    boolean matches(String name)
    {
        return regex.matcher(name).matches();
    }

    /** The pattern as a regular expression for the whole name. */
    static String regex(String pattern)
    {
        StringBuilder regex = new StringBuilder();
        int i = 0;
        while (i < pattern.length()) {
            char c = pattern.charAt(i);
            if (c == '*') {
                regex.append(".*");
                i++;
            } else if (c == '?') {
                regex.append('.');
                i++;
            } else if (c == '[') {
                int end = classEnd(pattern, i);
                if (end < 0) {
                    regex.append(Pattern.quote("["));
                    i++;
                } else {
                    regex.append(characterClass(pattern.substring(i + 1, end)));
                    i = end + 1;
                }
            } else {
                int next = i;
                while (next < pattern.length() && "*?[".indexOf(pattern.charAt(next)) < 0) {
                    next++;
                }
                regex.append(Pattern.quote(pattern.substring(i, next)));
                i = next;
            }
        }
        return regex.toString();
    }

    /** The index of the {@code ]} that closes the set opening at {@code start}, or -1. A {@code ]} right after {@code [} or {@code [!} is a member. */
    private static int classEnd(String pattern, int start)
    {
        int i = start + 1;
        if (i < pattern.length() && pattern.charAt(i) == '!') {
            i++;
        }
        if (i < pattern.length() && pattern.charAt(i) == ']') {
            i++;
        }
        return pattern.indexOf(']', i);
    }

    private static String characterClass(String members)
    {
        boolean negated = members.startsWith("!");
        String body = negated ? members.substring(1) : members;
        StringBuilder regex = new StringBuilder(negated ? "[^" : "[");
        for (int i = 0; i < body.length(); i++) {
            char c = body.charAt(i);
            boolean range = c == '-' && i > 0 && i < body.length() - 1;
            if (range) {
                regex.append('-');
            } else if ("\\^[]&-".indexOf(c) >= 0) {
                regex.append('\\').append(c);
            } else {
                regex.append(c);
            }
        }
        return regex.append(']').toString();
    }
}
