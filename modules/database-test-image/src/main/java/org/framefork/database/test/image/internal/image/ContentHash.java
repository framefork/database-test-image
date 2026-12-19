package org.framefork.database.test.image.internal.image;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.HexFormat;
import java.util.List;
import java.util.stream.Stream;

/**
 * The hash of the working directory, which names the content of an image.
 *
 * <p>SHA-256 over every file but the marker and the {@link ImageManifest}, whose tag depends on this hash, in the order of their relative paths with {@code /}: for each file its path, a NUL byte, its bytes and a NUL
 * byte. The first twelve hexadecimal digits are the hash. The Dockerfile holds the base image, the credentials, the bake mode and the platforms, so a
 * change of any of them changes the hash, as a change of a script does.
 */
public final class ContentHash
{

    public static final int LENGTH = 12;

    private static final DateTimeFormatter TAG_TIME = DateTimeFormatter.ofPattern("yyyyMMddHHmm").withZone(ZoneOffset.UTC);

    private ContentHash()
    {
    }

    public static String of(Path directory)
    {
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
        Path root;
        try {
            // A working directory reached through a symbolic link: Files.walk does not follow the start, so it would hash nothing.
            root = directory.toRealPath();
        } catch (IOException e) {
            throw new ImageException("Cannot read the working directory " + directory + ": " + e.getMessage(), e);
        }
        try (Stream<Path> walk = Files.walk(root)) {
            List<Path> files = walk.filter(Files::isRegularFile)
                .filter(file -> !List.of(WorkingDirectory.MARKER, ImageManifest.FILE).contains(relative(root, file)))
                .sorted((a, b) -> relative(root, a).compareTo(relative(root, b)))
                .toList();
            if (files.stream().noneMatch(file -> relative(root, file).equals(ImageFiles.DOCKERFILE))) {
                throw new ImageException("The working directory " + directory + " holds no " + ImageFiles.DOCKERFILE + ", so its content cannot name an image");
            }
            for (Path file : files) {
                digest.update(relative(root, file).getBytes(StandardCharsets.UTF_8));
                digest.update((byte) 0);
                digest.update(Files.readAllBytes(file));
                digest.update((byte) 0);
            }
        } catch (IOException e) {
            throw new ImageException("Cannot read the working directory " + directory + ": " + e.getMessage(), e);
        }
        return HexFormat.of().formatHex(digest.digest()).substring(0, LENGTH);
    }

    /** {@code <yyyyMMddHHmm>-<hash>}, with the start of the build in UTC. */
    public static String tag(Instant buildStart, String hash)
    {
        return TAG_TIME.format(buildStart) + "-" + hash;
    }

    private static String relative(Path directory, Path file)
    {
        return directory.relativize(file).toString().replace(file.getFileSystem().getSeparator(), "/");
    }
}
