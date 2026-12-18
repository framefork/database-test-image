package org.framefork.database.test.image.internal.archive;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.zip.CRC32;

/**
 * The checksum Flyway stores for a versioned SQL migration: one CRC32 over the UTF-8 bytes of every line without its line break, after one byte order
 * mark at the start of the file is removed, as a signed 32-bit number.
 *
 * <p>Flyway splits lines as {@link java.io.BufferedReader#readLine()} does, on LF, CR and CRLF only. So the kind of line breaks, a missing last line
 * break and empty lines do not change the checksum. Versioned migrations are hashed before placeholders are replaced, so placeholders need no handling.
 *
 * <p>Only UTF-8 is supported, Flyway's default encoding. A project that sets another {@code flyway.encoding} cannot archive.
 */
public final class FlywayChecksum
{

    private FlywayChecksum()
    {
    }

    /**
     * Returns the checksum of the content of a migration file.
     *
     * @throws CharacterCodingException when the content is not UTF-8
     */
    public static int of(byte[] content) throws CharacterCodingException
    {
        String text = StandardCharsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(content))
            .toString();
        if (text.startsWith("﻿")) {
            text = text.substring(1);
        }

        CRC32 crc = new CRC32();
        int lineStart = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '\n' || c == '\r') {
                crc.update(text.substring(lineStart, i).getBytes(StandardCharsets.UTF_8));
                lineStart = i + 1;
            }
        }
        crc.update(text.substring(lineStart).getBytes(StandardCharsets.UTF_8));
        return (int) crc.getValue();
    }
}
