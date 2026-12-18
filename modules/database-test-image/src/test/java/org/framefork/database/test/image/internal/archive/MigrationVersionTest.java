package org.framefork.database.test.image.internal.archive;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Objects;
import org.junit.jupiter.api.Test;

class MigrationVersionTest
{

    @Test
    void comparesPartsAsNumbers()
    {
        assertThat(version("007")).isEqualTo(version("7")).hasSameHashCodeAs(version("7"));
        assertThat(version("1.0")).isEqualTo(version("1")).hasSameHashCodeAs(version("1"));
        assertThat(version("1.0.0")).isEqualByComparingTo(version("1"));
        assertThat(version("1.10")).isGreaterThan(version("1.9"));
        assertThat(version("2")).isGreaterThan(version("1.99"));
        assertThat(version("1.0.1")).isGreaterThan(version("1"));
        assertThat(version("99999999999999999999999.1")).isGreaterThan(version("99999999999999999999999"));
    }

    @Test
    void readsUnderscoresAsDotsAndKeepsTheText()
    {
        MigrationVersion version = version("2026_01_31_1200");

        assertThat(version).isEqualTo(version("2026.1.31.1200"));
        assertThat(version.text()).isEqualTo("2026.01.31.1200");
        assertThat(version("007").text()).isEqualTo("007");
    }

    @Test
    void refusesWhatFlywayRefuses()
    {
        assertThat(MigrationVersion.parse("")).isNull();
        assertThat(MigrationVersion.parse("1.")).isNull();
        assertThat(MigrationVersion.parse(".1")).isNull();
        assertThat(MigrationVersion.parse("1..2")).isNull();
        assertThat(MigrationVersion.parse("1a")).isNull();
        assertThat(MigrationVersion.parse("1-2")).isNull();
    }

    private static MigrationVersion version(String text)
    {
        return Objects.requireNonNull(MigrationVersion.parse(text));
    }
}
