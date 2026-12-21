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
import java.util.Comparator;
import java.util.HexFormat;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Stream;
import org.framefork.database.test.image.internal.connection.Engine;
import org.framefork.database.test.image.internal.schema.ScriptHeader;

/**
 * The hash of what decides the content of an image, which names it in the tag.
 *
 * <p>SHA-256 over the scheme {@value #SCHEME}, the {@linkplain ImageFiles#BAKE_PROCEDURE_VERSION bake procedure}, the {@linkplain #settings settings} and
 * every file of {@code init.d} in the order of their names, the generated scripts without their {@link ScriptHeader}. Each value is its name, a NUL byte,
 * its bytes and a NUL byte. The first twelve hexadecimal digits are the hash.
 *
 * <p>The generated Dockerfile and scripts are not hashed: a release that changes their text but not what they do keeps every tag. The bake procedure
 * stands in for them. The marker and the {@link ImageManifest} are not hashed either; the manifest's tag depends on this hash.
 */
public final class ContentHash
{

    public static final int LENGTH = 12;

    /** Names the way this class hashes, so another way can never give the same hash. */
    static final String SCHEME = "database-test-image content 2";

    /** The scripts that {@link WorkingDirectory} generates into {@code init.d}, which start with a {@link ScriptHeader}. */
    private static final Set<String> GENERATED_SCRIPTS = Set.of("10-schema.sql", "20-data.sql", "30-triggers.sql");

    private static final DateTimeFormatter TAG_TIME = DateTimeFormatter.ofPattern("yyyyMMddHHmm").withZone(ZoneOffset.UTC);

    private ContentHash()
    {
    }

    /**
     * The hash of a working directory that {@link WorkingDirectory#write} wrote for the spec.
     *
     * @throws ImageException when the directory has no {@code init.d}, or a file cannot be read
     */
    public static String of(Path directory, ImageSpec spec)
    {
        MessageDigest digest = sha256();
        update(digest, "scheme", SCHEME.getBytes(StandardCharsets.UTF_8));
        update(digest, "bakeProcedure", String.valueOf(ImageFiles.BAKE_PROCEDURE_VERSION).getBytes(StandardCharsets.UTF_8));
        update(digest, "settings", settings(spec).getBytes(StandardCharsets.UTF_8));
        Path init = directory.resolve(WorkingDirectory.INIT_DIRECTORY);
        if (!Files.isDirectory(init)) {
            throw new ImageException("The working directory " + directory + " holds no " + WorkingDirectory.INIT_DIRECTORY + "/, so its content cannot name an image");
        }
        try (Stream<Path> list = Files.list(init)) {
            for (Path file : list.filter(Files::isRegularFile).sorted(Comparator.comparing(path -> path.getFileName().toString())).toList()) {
                String name = file.getFileName().toString();
                byte[] bytes = Files.readAllBytes(file);
                if (GENERATED_SCRIPTS.contains(name)) {
                    bytes = ScriptHeader.strip(new String(bytes, StandardCharsets.UTF_8)).getBytes(StandardCharsets.UTF_8);
                }
                update(digest, WorkingDirectory.INIT_DIRECTORY + "/" + name, bytes);
            }
        } catch (IOException e) {
            throw new ImageException("Cannot read the working directory " + directory + ": " + e.getMessage(), e);
        }
        return hex(digest);
    }

    /**
     * The hash of the settings of an image, which validate can compute without production: the engine, the bake mode, the base image or the text of the
     * Dockerfile, the platforms, the credentials, and the before and after files with their names in {@code init.d}. The marker of the working directory
     * records it.
     *
     * <p>The files are hashed with their lines joined by line feeds, so a checkout with CRLF line endings gives the same settings and validate does not
     * depend on them. The Dockerfile is used that way too, so it gives the same image. The before and after files reach {@code init.d} byte for byte,
     * where a CR inside a string literal is data, so {@link #of} still hashes their bytes there.
     *
     * @throws ImageException when the Dockerfile or a before or after file cannot be read
     */
    public static String settings(ImageSpec spec)
    {
        MessageDigest digest = sha256();
        update(digest, "engine", spec.engine().name().getBytes(StandardCharsets.UTF_8));
        update(digest, "bake", spec.bake().configValue().getBytes(StandardCharsets.UTF_8));
        Path dockerfile = spec.dockerfile();
        if (dockerfile != null) {
            update(digest, "dockerfile", withLineFeeds(read(dockerfile, "The Dockerfile " + dockerfile + " of the image")));
        } else {
            update(digest, "base", Objects.requireNonNull(spec.base()).getBytes(StandardCharsets.UTF_8));
        }
        update(digest, "platforms", String.join(",", spec.platforms()).getBytes(StandardCharsets.UTF_8));
        ImageCredentials credentials = spec.credentials();
        update(digest, "user", credentials.user().getBytes(StandardCharsets.UTF_8));
        update(digest, "password", credentials.password().getBytes(StandardCharsets.UTF_8));
        update(digest, "database", credentials.database().getBytes(StandardCharsets.UTF_8));
        if (spec.engine() == Engine.MYSQL) {
            update(digest, "rootPassword", credentials.effectiveRootPassword().getBytes(StandardCharsets.UTF_8));
        }
        for (int i = 0; i < spec.before().size(); i++) {
            Path file = spec.before().get(i);
            update(digest, "before/" + WorkingDirectory.initName(i, file), withLineFeeds(read(file, "The before file " + file)));
        }
        for (int i = 0; i < spec.after().size(); i++) {
            Path file = spec.after().get(i);
            update(digest, "after/" + WorkingDirectory.initName(90 + i, file), withLineFeeds(read(file, "The after file " + file)));
        }
        return hex(digest);
    }

    /** {@code <yyyyMMddHHmm>-<hash>}, with the start of the build in UTC. */
    public static String tag(Instant buildStart, String hash)
    {
        return TAG_TIME.format(buildStart) + "-" + hash;
    }

    private static byte[] read(Path file, String what)
    {
        if (!Files.isRegularFile(file)) {
            throw new ImageException(what + " does not exist");
        }
        try {
            return Files.readAllBytes(file);
        } catch (IOException e) {
            throw new ImageException("Cannot read " + file + ": " + e.getMessage(), e);
        }
    }

    /** The lines of the file joined by line feeds, as {@link ImageFiles} reads a Dockerfile; ISO-8859-1 keeps every byte, in any encoding. */
    private static byte[] withLineFeeds(byte[] bytes)
    {
        return String.join("\n", new String(bytes, StandardCharsets.ISO_8859_1).lines().toList()).getBytes(StandardCharsets.ISO_8859_1);
    }

    private static void update(MessageDigest digest, String name, byte[] value)
    {
        digest.update(name.getBytes(StandardCharsets.UTF_8));
        digest.update((byte) 0);
        digest.update(value);
        digest.update((byte) 0);
    }

    private static MessageDigest sha256()
    {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String hex(MessageDigest digest)
    {
        return HexFormat.of().formatHex(digest.digest()).substring(0, LENGTH);
    }
}
