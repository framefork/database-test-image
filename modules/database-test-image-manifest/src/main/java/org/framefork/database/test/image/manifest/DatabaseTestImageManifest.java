package org.framefork.database.test.image.manifest;

import java.io.IOException;
import java.io.Serial;
import java.io.Serializable;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;
import org.framefork.database.test.image.manifest.internal.JsonDocuments;
import org.framefork.database.test.image.manifest.internal.JsonReadException;
import org.framefork.database.test.image.manifest.internal.NoJsonLibraryException;

/**
 * The manifest {@value #FILE_NAME}, which database-test-image writes into the working directory of an image after each build: what the image holds, for
 * build logic that pulls or starts it and for the tests that use it, such as the tables a cleanup between tests must leave alone.
 *
 * <p>The reader knows format version {@value #FORMAT_VERSION}. It refuses any other version and any manifest that lacks a field it needs. It ignores
 * fields it does not know, which a later release may add within the same version. The JSON library binds the text to these records directly, and their
 * constructors check it; the messages of other problems, such as a field of the wrong type, are the library's own.
 *
 * <p>The module brings no JSON library: it binds the manifest with Jackson 2, Jackson 3 or Gson, the first that is on the class path. The Gradle plugin
 * brings Gson onto the build script class path.
 *
 * <pre>{@code
 * DatabaseTestImageManifest manifest = DatabaseTestImageManifest.locate("src/test/docker/shop");
 * String image = manifest.image().reference();
 * Database shop = manifest.database("shop");
 * }</pre>
 *
 * @param formatVersion the version of the format, always {@value #FORMAT_VERSION}
 * @param engine the database engine of the image
 * @param image the repository and the tag of the image
 * @param credentials the accounts the image bakes in
 * @param databases the database entries of the image, unmodifiable
 */
public record DatabaseTestImageManifest(int formatVersion, Engine engine, Image image, Credentials credentials, List<Database> databases) implements Serializable
{

    /** The name of the manifest in the working directory of an image. */
    public static final String FILE_NAME = "database-test-image.json";

    /** The only format version this reader knows. */
    public static final int FORMAT_VERSION = 1;

    @Serial
    private static final long serialVersionUID = 1L;

    /**
     * Checks the format version first, so a manifest of another version is refused for its version, whatever else it lacks.
     *
     * @throws ManifestException when the format version is not {@value #FORMAT_VERSION}, or a component is missing
     */
    public DatabaseTestImageManifest
    {
        if (formatVersion == 0) {
            throw new ManifestException("formatVersion is missing");
        }
        if (formatVersion != FORMAT_VERSION) {
            throw new ManifestException("formatVersion " + formatVersion + " is unknown to this reader, which reads version " + FORMAT_VERSION
                + "; read it with the database-test-image-manifest of the database-test-image release that wrote it");
        }
        if (engine == null) {
            throw new ManifestException("engine is missing, or none of mysql, postgres");
        }
        Required.value(image, "image");
        Required.value(credentials, "credentials");
        databases = Required.list(databases, "databases");
    }

    /**
     * The database entry of the name.
     *
     * @param name the name of the entry in the configuration, not its schema name
     * @throws IllegalArgumentException when the manifest has no entry of the name
     */
    public Database database(String name)
    {
        return databases.stream()
            .filter(database -> database.name().equals(name))
            .findFirst()
            .orElseThrow(() -> new IllegalArgumentException("The manifest has no database entry named " + name + "; it has "
                + (databases.isEmpty() ? "none" : databases.stream().map(Database::name).collect(Collectors.joining(", ")))));
    }

    /**
     * Reads the manifest of a file, or of {@value #FILE_NAME} in a directory.
     *
     * <p>In Gradle build logic, read the text with {@code providers.fileContents(...)} and pass it to {@link #parse} instead, so that the configuration cache
     * tracks the file in every setup.
     *
     * @param path the manifest, or the working directory of the image
     * @throws ManifestException when the file does not exist or cannot be read, or holds no manifest this reader knows
     */
    public static DatabaseTestImageManifest load(Path path)
    {
        Path file = Files.isDirectory(path) ? path.resolve(FILE_NAME) : path;
        if (!Files.isRegularFile(file)) {
            throw new ManifestException("There is no manifest at " + file);
        }
        String text;
        try {
            text = Files.readString(file);
        } catch (IOException e) {
            throw new ManifestException("Cannot read " + file + ": " + e, e);
        }
        return read(text, file.toString());
    }

    /**
     * Reads the manifest of an image whose working directory has the relative path in the current directory or the nearest of its parents that holds the
     * manifest there, so a test finds it both when it runs in its module's directory, as under Gradle, and when it runs in the repository's root.
     *
     * @param relativePath the working directory of the image, such as {@code src/test/docker/shop}, or its manifest
     * @throws ManifestException when none of these directories holds the manifest, or the manifest cannot be read
     * @throws IllegalArgumentException when the path is absolute; {@link #load} takes one
     */
    public static DatabaseTestImageManifest locate(String relativePath)
    {
        return locate(relativePath, Path.of("").toAbsolutePath());
    }

    static DatabaseTestImageManifest locate(String relativePath, Path start)
    {
        Path relative = Path.of(relativePath);
        if (relative.isAbsolute()) {
            throw new IllegalArgumentException(relativePath + " is absolute; locate takes a path relative to the current directory or one of its parents, load an absolute one");
        }
        List<Path> tried = new ArrayList<>();
        for (Path directory = start.toAbsolutePath().normalize(); directory != null; directory = directory.getParent()) {
            Path candidate = directory.resolve(relative);
            Path file = Files.isDirectory(candidate) ? candidate.resolve(FILE_NAME) : candidate;
            if (Files.isRegularFile(file)) {
                return load(file);
            }
            tried.add(file);
        }
        throw new ManifestException("Neither " + start + " nor any of its parents holds a manifest at " + relativePath + "; tried "
            + tried.stream().map(Path::toString).collect(Collectors.joining(", ")));
    }

    /**
     * Reads a manifest from its text.
     *
     * @throws ManifestException when the text is no valid JSON, or no manifest this reader knows
     */
    public static DatabaseTestImageManifest parse(String json)
    {
        return read(json, "The manifest");
    }

    private static DatabaseTestImageManifest read(String text, String source)
    {
        DatabaseTestImageManifest manifest;
        try {
            manifest = JsonDocuments.read(text, DatabaseTestImageManifest.class);
        } catch (NoJsonLibraryException e) {
            throw new ManifestException(source + ": the reader needs a JSON library on the class path and found none; add one of "
                + String.join(", ", JsonDocuments.supportedArtifacts()) + " (on the module path, also resolve its module, for example with --add-modules)", e);
        } catch (ManifestException e) {
            throw new ManifestException(source + ": " + e.getMessage(), e);
        } catch (JsonReadException e) {
            // A JSON library wraps what a record's constructor threw.
            for (Throwable cause = e.getCause(); cause != null; cause = cause.getCause()) {
                if (cause instanceof ManifestException problem) {
                    throw new ManifestException(source + ": " + problem.getMessage(), e);
                }
            }
            throw new ManifestException(source + " is no valid manifest: " + e.getMessage(), e);
        }
        if (manifest == null) {
            throw new ManifestException(source + " is no valid manifest: the document is null");
        }
        return manifest;
    }
}
