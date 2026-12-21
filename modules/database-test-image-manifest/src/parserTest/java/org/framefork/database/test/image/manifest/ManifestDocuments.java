package org.framefork.database.test.image.manifest;

import java.util.List;

/** The documents every parser suite reads, written as database-test-image writes them with Gson: pretty-printed, no HTML escaping, a final line break. */
final class ManifestDocuments
{

    /** The system property each suite sets to the name of the JSON library it has, or {@code withoutjsonlibrary}. */
    static final String EXPECTED_LIBRARY = "manifest.expectedBackend";

    /** The class each supported library is found by, by the library's name. */
    static final List<List<String>> PROBES = List.of(
        List.of("jackson2", "com.fasterxml.jackson.databind.ObjectMapper"),
        List.of("jackson3", "tools.jackson.databind.ObjectMapper"),
        List.of("gson", "com.google.gson.Strictness"));

    static final String MYSQL = """
        {
          "formatVersion": 1,
          "engine": "mysql",
          "image": {
            "repository": "registry.example.com/team/shop-mysql",
            "tag": "202612181000-3f9a0c41b2de"
          },
          "credentials": {
            "user": "test",
            "password": "test",
            "database": "shop"
          },
          "databases": [
            {
              "name": "shop",
              "schemaName": "shop",
              "dataTables": [
                "countries",
                "currencies"
              ],
              "historyTables": [
                "flyway_schema_history"
              ]
            },
            {
              "name": "tenant",
              "schemaName": "tenant_a",
              "dataTables": [],
              "historyTables": [
                "flyway_schema_history"
              ]
            }
          ]
        }
        """;

    static final String MYSQL_WITH_ROOT_PASSWORD = """
        {
          "formatVersion": 1,
          "engine": "mysql",
          "image": {
            "repository": "registry.example.com/team/shop-mysql",
            "tag": "202612181000-3f9a0c41b2de"
          },
          "credentials": {
            "user": "app",
            "password": "app-secret",
            "database": "shop",
            "rootPassword": "root-secret"
          },
          "databases": []
        }
        """;

    static final String POSTGRES = """
        {
          "formatVersion": 1,
          "engine": "postgres",
          "image": {
            "repository": "registry.example.com:5000/team/shop-postgres",
            "tag": "202612181000-3f9a0c41b2de"
          },
          "credentials": {
            "user": "test",
            "password": "test",
            "database": "shop"
          },
          "databases": [
            {
              "name": "app",
              "schemaName": "app",
              "dataTables": [
                "currencies"
              ],
              "historyTables": [
                "flyway_schema_history",
                "schema_version"
              ]
            }
          ]
        }
        """;

    /**
     * Every escape Gson writes with HTML escaping off: quote, backslash, the short forms of control characters, the six-character form for the other control
     * characters and for the line and paragraph separators, and any other character as it is, beyond ASCII too. Then the escapes another writer may use: an
     * escaped slash, and the six-character form for any character, a surrogate pair among them.
     */
    static final String ESCAPES = """
        {
          "formatVersion": 1,
          "engine": "mysql",
          "image": {
            "repository": "registry.example.com/team/shop-mysql",
            "tag": "202612181000-3f9a0c41b2de"
          },
          "credentials": {
            "user": "u\\"s\\\\e\\nr\\t\\b\\f\\r\\u0001\\u001f\\u2028\\u2029<>&='",
            "password": "Příliš žluťoučký kůň 🐎 名前",
            "database": "a\\/b \\u017elu\\u0165ou\\u010dk\\u00fd \\ud83d\\udc0e \\u540d\\u524d",
            "rootPassword": ""
          },
          "databases": []
        }
        """;

    static final String ESCAPED_USER = "u\"s\\e\nr\t\b\f\r\u0001\u001f\u2028\u2029<>&='";

    static final String NON_ASCII_PASSWORD = "Příliš žluťoučký kůň \uD83D\uDC0E 名前";

    static final String UNICODE_ESCAPED_DATABASE = "a/b žluťoučký \uD83D\uDC0E 名前";

    /** {@link #MYSQL} with an unknown field of every JSON type on each level. */
    static final String UNKNOWN_FIELDS = """
        {
          "formatVersion": 1,
          "comment": "added later",
          "engine": "mysql",
          "builtAt": 1734516000000,
          "ratio": -0.5e-3,
          "huge": 1e400,
          "big": 123456789012345678901234567890,
          "pushed": true,
          "digest": null,
          "image": {
            "repository": "registry.example.com/team/shop-mysql",
            "tag": "202612181000-3f9a0c41b2de",
            "platforms": ["linux/amd64", "linux/arm64"],
            "labels": {"purpose": "tests", "nested": {"deeper": [1, 2.5, false, null, {}, []]}}
          },
          "credentials": {
            "user": "test",
            "password": "test",
            "database": "shop",
            "port": 3306,
            "rootPassword": null
          },
          "databases": [
            {
              "name": "shop",
              "schemaName": "shop",
              "dataTables": ["countries", "currencies"],
              "historyTables": ["flyway_schema_history"],
              "rows": {"countries": 250},
              "views": [],
              "readOnly": false
            }
          ],
          "extensions": [{"name": "x", "value": [true]}]
        }
        """;

    /** Text that is no valid JSON, which every library refuses: broken syntax, and {@link #MYSQL} with a leading zero, a trailing comma, or text after it. */
    static final List<String> MALFORMED = List.of(
        "",
        "   ",
        "{",
        "{\"formatVersion\": 1",
        "{\"formatVersion\" 1}",
        "{formatVersion: 1}",
        "{'formatVersion': 1}",
        "{\"formatVersion\": NaN}",
        "{\"formatVersion\": \"a\\qb\"}",
        "{\"formatVersion\": tru}",
        "[1, 2",
        MYSQL.replace("\"formatVersion\": 1", "\"formatVersion\": 01"),
        MYSQL.replaceFirst("\n  \\]\n}\n$", "\n  ],\n}\n"),
        MYSQL + " {}",
        MYSQL + " x");

    private ManifestDocuments()
    {
    }

    /** {@link #MYSQL} without the first occurrence of the field, with its value, and without the comma that would be left trailing. */
    static String without(String field)
    {
        String text = MYSQL.replaceFirst("(?ms)^( *)\"" + field + "\": (?:[\\[{].*?^\\1[\\]}]|[^\\[{\\n]*?),?\\n", "");
        if (text.equals(MYSQL)) {
            throw new IllegalArgumentException(field);
        }
        return text.replaceAll(",(\\s*[}\\]])", "$1");
    }
}
