package org.framefork.database.test.image.internal.archive;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;
import org.flywaydb.core.internal.resolver.ChecksumCalculator;
import org.flywaydb.core.internal.resource.filesystem.FileSystemResource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

class FlywayChecksumTest
{

    @TempDir
    Path dir;

    static Stream<String> contents()
    {
        return Stream.of(
            "",
            "\n",
            "\r\n\r\n",
            "﻿",
            "﻿\n",
            "CREATE TABLE a (id int);",
            "CREATE TABLE a (id int);\n",
            "CREATE TABLE a (id int);\r\n",
            "CREATE TABLE a (id int);\r",
            "CREATE TABLE a (id int);\n\n\n",
            "\n\nCREATE TABLE a (id int);\n",
            "﻿CREATE TABLE a (id int);\n",
            "﻿﻿CREATE TABLE a (id int);\n",
            "SELECT 1;﻿\nSELECT 2;\n",
            "SELECT 1;\r\nSELECT 2;\rSELECT 3;\nSELECT 4;",
            "SELECT 1;\n\r\nSELECT 2;\r\r\n",
            "SELECT 'a b';\nSELECT 'c\u0085d';\nSELECT 'e\u000Cf';\n",
            "INSERT INTO t VALUES ('Žluťoučký kůň', '🐎', '${placeholder}');\n",
            "\tSELECT  1 ;  \n   \n");
    }

    @ParameterizedTest
    @MethodSource("contents")
    void equalsFlywaysChecksum(String content) throws IOException
    {
        Path file = dir.resolve("V1__test.sql");
        Files.writeString(file, content, StandardCharsets.UTF_8);

        int flyway = ChecksumCalculator.calculate(new FileSystemResource(null, file.toString(), StandardCharsets.UTF_8, false));

        assertThat(FlywayChecksum.of(Files.readAllBytes(file))).isEqualTo(flyway);
    }

    @Test
    void lineBreaksAByteOrderMarkAndEmptyLinesDoNotChangeIt() throws IOException
    {
        int checksum = FlywayChecksum.of(utf8("SELECT 1;\nSELECT 2;\n"));

        assertThat(FlywayChecksum.of(utf8("SELECT 1;\r\nSELECT 2;\r\n"))).isEqualTo(checksum);
        assertThat(FlywayChecksum.of(utf8("SELECT 1;\rSELECT 2;"))).isEqualTo(checksum);
        assertThat(FlywayChecksum.of(utf8("﻿SELECT 1;\n\n\nSELECT 2;"))).isEqualTo(checksum);
        assertThat(FlywayChecksum.of(utf8("SELECT 1;SELECT 2;"))).isEqualTo(checksum);
        assertThat(FlywayChecksum.of(utf8("SELECT 1; SELECT 2;"))).isNotEqualTo(checksum);
        assertThat(FlywayChecksum.of(new byte[0])).isZero();
    }

    @Test
    void refusesContentThatIsNotUtf8()
    {
        assertThatThrownBy(() -> FlywayChecksum.of("SELECT 'café';".getBytes(StandardCharsets.ISO_8859_1))).isInstanceOf(CharacterCodingException.class);
    }

    private static byte[] utf8(String text)
    {
        return text.getBytes(StandardCharsets.UTF_8);
    }
}
