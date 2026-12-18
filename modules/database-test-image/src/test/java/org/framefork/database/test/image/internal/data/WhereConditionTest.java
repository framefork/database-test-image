package org.framefork.database.test.image.internal.data;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.framefork.database.test.image.internal.connection.Engine;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class WhereConditionTest
{

    @ParameterizedTest
    @ValueSource(strings = {
        "iso_code IN ('CZ', 'SK')",
        "lower(name) LIKE 'a%' AND (id > 10 OR id < 0)",
        "created_at >= '2024-01-01' AND NOT (deleted)",
        "name = 'it''s; -- not a comment'",
        "CAST(amount AS DECIMAL(10, 2)) > 1",
        "id IN (SELECT country_id FROM shop.regions WHERE active)",
        "COALESCE(note, '') <> '' AND EXISTS (SELECT 1 FROM shop.x)",
        "`select` = 1",
        "DATE_FORMAT(created_at, '%Y') = '2024' AND created_at < CURDATE() AND UNIX_TIMESTAMP(created_at) > 0",
        "STR_TO_DATE(day, '%Y-%m-%d') IS NOT NULL AND FIND_IN_SET('a', tags) > 0 AND JSON_VALUE(js, '$.a') = 'b'",
    })
    void acceptsConditionsOnMySql(String where)
    {
        assertThat(WhereCondition.problems(Engine.MYSQL, "w", where)).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "code = ANY (ARRAY['CZ', 'SK'])",
        "amount::numeric(10, 2) > 1",
        "tags @> '{a}' AND data ? 'key'",
        "name = E'a\\'; b'",
        "\"Name\" = 'x' AND substring(code FROM 1 FOR 2) = 'CZ'",
        "tags[1] = 'x' AND matrix[1][2] > 0",
        "to_char(created_at, 'YYYY') = '2024' AND md5(code) <> '' AND jsonb_extract_path_text(data, 'a') = 'b'",
    })
    void acceptsConditionsOnPostgres(String where)
    {
        assertThat(WhereCondition.problems(Engine.POSTGRESQL, "w", where)).isEmpty();
    }

    @Test
    void refusesASecondStatement()
    {
        assertThat(WhereCondition.problems(Engine.POSTGRESQL, "w", "1 = 1; SELECT pg_sleep(10)")).containsExactly("w holds a semicolon; it must be one condition");
        assertThat(WhereCondition.problems(Engine.MYSQL, "w", "name = 'a\\'; DROP TABLE x; --'")).isEmpty();
        assertThat(WhereCondition.problems(Engine.POSTGRESQL, "w", "name = 'a\\'; DROP TABLE x; --'")).containsExactly("w holds a semicolon; it must be one condition");
    }

    @Test
    void refusesComments()
    {
        assertThat(WhereCondition.problems(Engine.MYSQL, "w", "1 = 1 -- rest")).containsExactly("w holds a comment; remove it");
        assertThat(WhereCondition.problems(Engine.MYSQL, "w", "1 = 1 # rest")).containsExactly("w holds a comment; remove it");
        assertThat(WhereCondition.problems(Engine.MYSQL, "w", "1 = 1 /*! OR SLEEP(5) */")).containsExactly("w holds a comment; remove it");
        assertThat(WhereCondition.problems(Engine.POSTGRESQL, "w", "a # b = 1")).isEmpty();
    }

    @Test
    void refusesEscapingTheParentheses()
    {
        assertThat(WhereCondition.problems(Engine.POSTGRESQL, "w", "1 = 1) OR (1 = 1")).containsExactly("w closes a parenthesis that it did not open");
        assertThat(WhereCondition.problems(Engine.POSTGRESQL, "w", "(1 = 1")).containsExactly("w does not close every parenthesis that it opens");
        assertThat(WhereCondition.problems(Engine.POSTGRESQL, "w", "name = 'x")).containsExactly("w has a string or quoted name without its closing '");
        assertThat(WhereCondition.problems(Engine.POSTGRESQL, "w", "  ")).containsExactly("w is empty");
    }

    @Test
    void refusesFunctionsOutsideTheAllowList()
    {
        assertThat(WhereCondition.problems(Engine.MYSQL, "w", "id = uuid_short()")).singleElement().asString()
            .startsWith("w calls the function uuid_short, which a where condition may not call. It may call: abs, array_length, avg,");
        assertThat(WhereCondition.problems(Engine.POSTGRESQL, "w", "pg_catalog.lower(x) = 'a'")).containsExactly(
            "w calls the function lower with a qualified name; call it without its schema",
            "w names pg_catalog, which a where condition may not use");
        assertThat(WhereCondition.problems(Engine.POSTGRESQL, "w", "\"lower\"(x) = 'a'")).containsExactly("w calls the function lower by a quoted name; call it without quotes");
    }

    @Test
    void refusesDangerousNamesWherever()
    {
        for (String where : List.of("SLEEP(1) = 0", "id = (SELECT 1 FROM x WHERE GET_LOCK('a', 1))", "pg_sleep(1) IS NULL", "x.pg_terminate_backend", "1 = set_config('a', 'b', false)",
            "lo_import('/etc/passwd') > 0", "id IN (SELECT * FROM dblink('x', 'y'))", "LOAD_FILE('/etc/passwd') IS NULL", "BENCHMARK(1000000, md5('a')) = 0")) {
            assertThat(WhereCondition.problems(Engine.POSTGRESQL, "w", where)).as(where).anyMatch(line -> line.contains("which a where condition may not use"));
        }
        assertThat(WhereCondition.problems(Engine.MYSQL, "w", "`sleep`(1) = 0")).anyMatch(line -> line.contains("which a where condition may not use"));
    }

    @Test
    void refusesLockingReadsAndAssignments()
    {
        String refused = "w holds a locking read or an INTO, which a where condition may not use";
        assertThat(WhereCondition.problems(Engine.MYSQL, "w", "id IN (SELECT id FROM x FOR UPDATE)")).containsExactly(refused);
        assertThat(WhereCondition.problems(Engine.MYSQL, "w", "id IN (SELECT id FROM x LOCK IN SHARE MODE)")).containsExactly(refused);
        assertThat(WhereCondition.problems(Engine.POSTGRESQL, "w", "id IN (SELECT id FROM x FOR NO KEY UPDATE)")).containsExactly(refused);
        assertThat(WhereCondition.problems(Engine.MYSQL, "w", "id IN (SELECT id INTO @a FROM x)")).containsExactly(refused);
        assertThat(WhereCondition.problems(Engine.MYSQL, "w", "(@a := 1) = 1")).containsExactly("w assigns a variable with :=, which a where condition may not do");
        assertThat(WhereCondition.problems(Engine.POSTGRESQL, "w", "id > $1")).containsExactly("w holds a dollar sign; write strings in single quotes");
    }
}
