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
import org.jspecify.annotations.Nullable;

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
 * DatabaseTestImageManifest manifest = DatabaseTestImageManifest.locate("shop", "src/test/docker/shop");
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

    /**
     * The prefix of the system property that names the manifest of an image: {@code database-test-image.manifest.<image>} is the path of the image's
     * manifest. The Gradle plugin sets it on every {@code Test} task of the project that applies it; {@link #locate(String, String)} reads it.
     */
    public static final String SYSTEM_PROPERTY_PREFIX = "database-test-image.manifest.";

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
     * <p>{@link #locate(String, String)} first reads the system property that the Gradle plugin sets, and so finds the manifest from any directory.
     *
     * @param relativePath the working directory of the image, such as {@code src/test/docker/shop}, or its manifest
     * @throws ManifestException when none of these directories holds the manifest, or the manifest cannot be read
     * @throws IllegalArgumentException when the path is absolute; {@link #load} takes one
     */
    public static DatabaseTestImageManifest locate(String relativePath)
    {
        return locate(relativePath, Path.of("").toAbsolutePath());
    }

    /**
     * Reads the manifest of the image that the system property {@value #SYSTEM_PROPERTY_PREFIX}{@code <image>} names, and where it is not set, finds it as
     * {@link #locate(String)} does. The Gradle plugin sets the property on every {@code Test} task of the project that applies it, so the tests find the
     * manifest whatever their working directory is. The relative path is the way out for a run that Gradle does not start, such as an IDE's own runner;
     * there, set the property in the run configuration, or run the tests from the module's directory or one of its children.
     *
     * <p>When the property is set, it decides: a property that names no manifest fails, even when the relative path would find one.
     *
     * @param image the name of the image in {@code databaseTestImages { images { } }}, such as {@code shop}
     * @param relativePath the working directory of the image, such as {@code src/test/docker/shop}, or its manifest
     * @throws ManifestException when the property names no manifest, when it is not set and none of the directories holds the manifest, or when the
     *     manifest cannot be read
     * @throws IllegalArgumentException when the path is absolute; {@link #load} takes one
     */
    public static DatabaseTestImageManifest locate(String image, String relativePath)
    {
        return locate(image, relativePath, Path.of("").toAbsolutePath());
    }

    static DatabaseTestImageManifest locate(String image, String relativePath, Path start)
    {
        String property = SYSTEM_PROPERTY_PREFIX + image;
        String location = System.getProperty(property);
        if (location == null || location.isBlank()) {
            List<Path> tried = new ArrayList<>();
            Path file = walkUp(requireRelative(relativePath), start, tried);
            if (file == null) {
                throw new ManifestException(notFound(relativePath, start, tried) + "; the system property " + property + " is not set, which the Gradle plugin"
                    + " sets on the test tasks of the project that has the image");
            }
            return load(file);
        }
        requireRelative(relativePath);
        try {
            return load(Path.of(location));
        } catch (ManifestException e) {
            throw new ManifestException("The system property " + property + " names " + location + ": " + e.getMessage(), e);
        }
    }

    static DatabaseTestImageManifest locate(String relativePath, Path start)
    {
        List<Path> tried = new ArrayList<>();
        Path file = walkUp(requireRelative(relativePath), start, tried);
        if (file == null) {
            throw new ManifestException(notFound(relativePath, start, tried));
        }
        return load(file);
    }

    /** The manifest under the relative path in the start directory or the nearest of its parents, or null; adds every path it looked at to {@code tried}. */
    private static @Nullable Path walkUp(Path relative, Path start, List<Path> tried)
    {
        for (Path directory = start.toAbsolutePath().normalize(); directory != null; directory = directory.getParent()) {
            Path candidate = directory.resolve(relative);
            Path file = Files.isDirectory(candidate) ? candidate.resolve(FILE_NAME) : candidate;
            if (Files.isRegularFile(file)) {
                return file;
            }
            tried.add(file);
        }
        return null;
    }

    private static String notFound(String relativePath, Path start, List<Path> tried)
    {
        return "Neither " + start + " nor any of its parents holds a manifest at " + relativePath + "; tried " + tried.stream().map(Path::toString).collect(Collectors.joining(", "));
    }

    private static Path requireRelative(String relativePath)
    {
        Path relative = Path.of(relativePath);
        if (relative.isAbsolute()) {
            throw new IllegalArgumentException(relativePath + " is absolute; locate takes a path relative to the current directory or one of its parents, load an absolute one");
        }
        return relative;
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
