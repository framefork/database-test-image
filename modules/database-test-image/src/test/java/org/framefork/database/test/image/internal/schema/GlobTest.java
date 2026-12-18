package org.framefork.database.test.image.internal.schema;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class GlobTest
{

    @Test
    void aPatternWithoutWildcardsIsALiteral()
    {
        assertThat(Glob.isLiteral("orders")).isTrue();
        assertThat(Glob.isLiteral("order.items$x")).isTrue();
        assertThat(Glob.isLiteral("orders_*")).isFalse();
        assertThat(Glob.isLiteral("order?")).isFalse();
        assertThat(Glob.isLiteral("order[s]")).isFalse();
    }

    @Test
    void wildcardsMatchTheWholeNameCaseSensitively()
    {
        assertThat(Glob.of("orders*").matches("orders_tmp")).isTrue();
        assertThat(Glob.of("orders*").matches("orders")).isTrue();
        assertThat(Glob.of("orders*").matches("my_orders")).isFalse();
        assertThat(Glob.of("orders*").matches("Orders")).isFalse();
        assertThat(Glob.of("*_tmp_*").matches("orders_tmp_1")).isTrue();
        assertThat(Glob.of("order?").matches("orders")).isTrue();
        assertThat(Glob.of("order?").matches("order")).isFalse();
    }

    @Test
    void regexCharactersStandForThemselves()
    {
        assertThat(Glob.of("a.b").matches("a.b")).isTrue();
        assertThat(Glob.of("a.b").matches("axb")).isFalse();
        assertThat(Glob.of("a$(b)+*").matches("a$(b)+c")).isTrue();
        assertThat(Glob.of("a\\Eb*").matches("a\\Ebc")).isTrue();
    }

    @Test
    void setsMatchOneCharacter()
    {
        assertThat(Glob.of("log_[0-9]").matches("log_7")).isTrue();
        assertThat(Glob.of("log_[0-9]").matches("log_x")).isFalse();
        assertThat(Glob.of("log_[!0-9]").matches("log_x")).isTrue();
        assertThat(Glob.of("log_[!0-9]").matches("log_7")).isFalse();
        assertThat(Glob.of("a[]]b").matches("a]b")).isTrue();
        assertThat(Glob.of("a[^]b").matches("a^b")).isTrue();
        assertThat(Glob.of("a[-x]b").matches("a-b")).isTrue();
    }

    @Test
    void anUnclosedBracketStandsForItself()
    {
        assertThat(Glob.of("a[b").matches("a[b")).isTrue();
        assertThat(Glob.of("a[b*").matches("a[bc")).isTrue();
    }
}
