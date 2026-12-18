package org.framefork.database.test.image.internal.data;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;
import org.framefork.database.test.image.internal.connection.Engine;
import org.jspecify.annotations.Nullable;

/**
 * Checks the {@code where} of a data table before it goes to a production server.
 *
 * <p>The condition runs in a read-only session, but such a session still lets a statement take locks, sleep, change settings or read files. So the condition
 * must be one boolean expression: no semicolon, no comment, balanced parentheses, and calls only to functions of {@link #ALLOWED_FUNCTIONS}, which have no
 * side effects. Names of dangerous functions are refused wherever they appear, and so are locking reads. The query wraps the condition in parentheses on
 * lines of their own.
 *
 * <p>The check reads tokens, not a full grammar, so it refuses some harmless conditions, such as a column named like a refused function.
 */
public final class WhereCondition
{

    /** Functions without side effects that a condition may call, in lower case. */
    static final Set<String> ALLOWED_FUNCTIONS = Set.of(
        "abs", "array_length", "avg", "btrim", "cardinality", "cast", "ceil", "ceiling", "char_length", "character_length", "coalesce", "concat", "concat_ws", "convert",
        "count", "curdate", "current_date", "current_timestamp", "date", "date_add", "date_format", "date_part", "date_sub", "date_trunc", "datediff", "day", "extract",
        "find_in_set", "floor", "greatest", "if", "ifnull", "instr", "json_contains", "json_extract", "json_length", "json_unquote", "json_value", "jsonb_extract_path_text",
        "lcase", "least", "left", "length", "locate", "lower", "lpad", "ltrim", "max", "md5", "min", "mod", "month", "now", "nullif", "octet_length", "position",
        "regexp_like", "replace", "reverse", "right", "round", "rpad", "rtrim", "sign", "starts_with", "str_to_date", "strpos", "substr", "substring", "sum", "to_char",
        "trim", "trunc", "truncate", "ucase", "unix_timestamp", "upper", "year");

    /** Names refused wherever they appear, in lower case. */
    private static final Set<String> REFUSED_NAMES = Set.of("set_config", "get_lock", "release_lock", "release_all_locks", "sleep", "benchmark", "load_file");

    /** Prefixes of names refused wherever they appear, in lower case: PostgreSQL's administrative and large-object functions, and remote queries. */
    private static final List<String> REFUSED_PREFIXES = List.of("pg_", "lo_", "dblink");

    /** The words after {@code FOR} that make a locking read, such as {@code FOR UPDATE} or {@code FOR NO KEY UPDATE}. */
    private static final Set<String> LOCKING_AFTER_FOR = Set.of("update", "share", "no", "key");

    /** Words that may stand before an opening parenthesis without calling a function. */
    private static final Set<String> KEYWORDS_BEFORE_PARENTHESIS = Set.of(
        "all", "and", "any", "array", "between", "by", "case", "distinct", "else", "end", "escape", "except", "exists", "from", "having", "ilike", "in", "intersect",
        "is", "join", "like", "not", "on", "or", "row", "select", "similar", "some", "then", "union", "using", "values", "when", "where");

    private WhereCondition()
    {
    }

    /**
     * A line per problem of the condition, each starting with the subject.
     *
     * @param subject what the lines name the condition by, such as {@code source.shop: the where of countries}
     */
    public static List<String> problems(Engine engine, String subject, String where)
    {
        List<String> problems = new ArrayList<>();
        List<Token> tokens;
        try {
            tokens = tokens(engine, where);
        } catch (IllegalArgumentException e) {
            return List.of(subject + " " + e.getMessage());
        }
        if (tokens.isEmpty()) {
            return List.of(subject + " is empty");
        }
        Set<String> refused = new TreeSet<>();
        int depth = 0;
        for (int i = 0; i < tokens.size(); i++) {
            Token token = tokens.get(i);
            Token previous = i > 0 ? tokens.get(i - 1) : null;
            Token next = i + 1 < tokens.size() ? tokens.get(i + 1) : null;
            switch (token.type()) {
                case OPEN -> depth++;
                case CLOSE -> {
                    depth--;
                    if (depth < 0) {
                        problems.add(subject + " closes a parenthesis that it did not open");
                        return problems;
                    }
                }
                case WORD, QUOTED_NAME -> {
                    String name = token.text().toLowerCase(Locale.ROOT);
                    if (REFUSED_NAMES.contains(name) || REFUSED_PREFIXES.stream().anyMatch(name::startsWith)) {
                        refused.add(subject + " names " + token.text() + ", which a where condition may not use");
                        continue;
                    }
                    String following = next != null && next.type() == TokenType.WORD ? next.text().toLowerCase(Locale.ROOT) : "";
                    if (token.type() == TokenType.WORD && (name.equals("into") || (name.equals("for") && LOCKING_AFTER_FOR.contains(following))
                        || (name.equals("lock") && following.equals("in")))) {
                        refused.add(subject + " holds a locking read or an INTO, which a where condition may not use");
                    }
                    if (next != null && next.type() == TokenType.OPEN && next.text().equals("(") && !isTypeName(previous)) {
                        if (previous != null && previous.type() == TokenType.SYMBOL && previous.text().equals(".")) {
                            refused.add(subject + " calls the function " + token.text() + " with a qualified name; call it without its schema");
                        } else if (token.type() == TokenType.QUOTED_NAME) {
                            refused.add(subject + " calls the function " + token.text() + " by a quoted name; call it without quotes");
                        } else if (!ALLOWED_FUNCTIONS.contains(name) && !KEYWORDS_BEFORE_PARENTHESIS.contains(name)) {
                            refused.add(subject + " calls the function " + token.text() + ", which a where condition may not call. It may call: "
                                + String.join(", ", new TreeSet<>(ALLOWED_FUNCTIONS)));
                        }
                    }
                }
                case SYMBOL -> {
                    if (token.text().equals(":=")) {
                        refused.add(subject + " assigns a variable with :=, which a where condition may not do");
                    }
                }
                default -> {
                }
            }
        }
        if (depth != 0) {
            problems.add(subject + " does not close every parenthesis that it opens");
        }
        problems.addAll(refused);
        return problems;
    }

    /** Whether the word after this token is a type, as in {@code CAST(x AS numeric(10, 2))} or {@code x::varchar(10)}, and not a function. */
    private static boolean isTypeName(@Nullable Token previous)
    {
        if (previous == null) {
            return false;
        }
        return (previous.type() == TokenType.WORD && previous.text().equalsIgnoreCase("as")) || (previous.type() == TokenType.SYMBOL && previous.text().equals("::"));
    }

    enum TokenType
    {
        WORD,
        QUOTED_NAME,
        STRING,
        NUMBER,
        OPEN,
        CLOSE,
        SYMBOL,
    }

    record Token(TokenType type, String text)
    {
    }

    /**
     * The tokens of the condition without white space.
     *
     * @throws IllegalArgumentException with the rest of a sentence that names the condition, for a semicolon, a comment, a dollar sign, or a string or
     *     quoted name without its end
     */
    static List<Token> tokens(Engine engine, String where)
    {
        boolean mysql = engine == Engine.MYSQL;
        List<Token> tokens = new ArrayList<>();
        int i = 0;
        int length = where.length();
        while (i < length) {
            char c = where.charAt(i);
            char next = i + 1 < length ? where.charAt(i + 1) : '\0';
            if (Character.isWhitespace(c)) {
                i++;
            } else if (c == ';') {
                throw new IllegalArgumentException("holds a semicolon; it must be one condition");
            } else if ((c == '-' && next == '-') || (c == '/' && next == '*') || (mysql && c == '#')) {
                throw new IllegalArgumentException("holds a comment; remove it");
            } else if (c == '$') {
                throw new IllegalArgumentException("holds a dollar sign; write strings in single quotes");
            } else if (c == '\'' || (mysql && c == '"')) {
                boolean backslashes = mysql || isEscapeStringPrefix(tokens, where, i);
                int end = endOfQuoted(where, i, c, backslashes);
                tokens.add(new Token(TokenType.STRING, where.substring(i, end)));
                i = end;
            } else if (c == '"' || (mysql && c == '`')) {
                int end = endOfQuoted(where, i, c, false);
                tokens.add(new Token(TokenType.QUOTED_NAME, where.substring(i + 1, end - 1).replace(String.valueOf(c) + c, String.valueOf(c))));
                i = end;
            } else if (Character.isLetter(c) || c == '_') {
                int end = i + 1;
                while (end < length && (Character.isLetterOrDigit(where.charAt(end)) || where.charAt(end) == '_' || where.charAt(end) == '$')) {
                    end++;
                }
                tokens.add(new Token(TokenType.WORD, where.substring(i, end)));
                i = end;
            } else if (Character.isDigit(c) || (c == '.' && Character.isDigit(next))) {
                int end = i + 1;
                while (end < length && (Character.isLetterOrDigit(where.charAt(end)) || where.charAt(end) == '.')) {
                    end++;
                }
                tokens.add(new Token(TokenType.NUMBER, where.substring(i, end)));
                i = end;
            } else if (c == '(' || c == '[') {
                tokens.add(new Token(TokenType.OPEN, String.valueOf(c)));
                i++;
            } else if (c == ')' || c == ']') {
                tokens.add(new Token(TokenType.CLOSE, String.valueOf(c)));
                i++;
            } else if (c == ':' && (next == ':' || next == '=')) {
                tokens.add(new Token(TokenType.SYMBOL, where.substring(i, i + 2)));
                i += 2;
            } else {
                tokens.add(new Token(TokenType.SYMBOL, String.valueOf(c)));
                i++;
            }
        }
        return tokens;
    }

    /** Whether a PostgreSQL string is an escape string, {@code E'…'}, whose backslashes escape. */
    private static boolean isEscapeStringPrefix(List<Token> tokens, String where, int quote)
    {
        if (tokens.isEmpty() || quote == 0 || Character.isWhitespace(where.charAt(quote - 1))) {
            return false;
        }
        Token last = tokens.getLast();
        return last.type() == TokenType.WORD && last.text().equalsIgnoreCase("e");
    }

    /** The index after the closing quote of a string or quoted name that starts at {@code start}. A doubled quote stands for itself. */
    private static int endOfQuoted(String where, int start, char quote, boolean backslashes)
    {
        int i = start + 1;
        while (i < where.length()) {
            char c = where.charAt(i);
            if (backslashes && c == '\\') {
                i += 2;
            } else if (c == quote) {
                if (i + 1 < where.length() && where.charAt(i + 1) == quote) {
                    i += 2;
                } else {
                    return i + 1;
                }
            } else {
                i++;
            }
        }
        throw new IllegalArgumentException("has a string or quoted name without its closing " + quote);
    }
}
