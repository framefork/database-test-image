package org.framefork.database.test.image.internal.image;

import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.Set;
import org.framefork.database.test.image.internal.connection.Engine;
import org.jspecify.annotations.Nullable;

/**
 * {@value #FILE} in the working directory: what the image holds, for the tests that use it, such as which tables per-test cleanup must leave alone.
 *
 * <pre>
 * {
 *   "formatVersion": 1,
 *   "engine": "mysql",
 *   "image": {"repository": "registry.example.com/team/shop-mysql", "tag": "202612181000-3f9a0c41b2de"},
 *   "credentials": {"user": "test", "password": "test", "database": "shop"},
 *   "databases": [
 *     {"name": "shop", "schemaName": "shop", "dataTables": ["currencies"], "historyTables": ["flyway_schema_history"]}
 *   ]
 * }
 * </pre>
 *
 * <p>The tag depends on the hash of the working directory, so the manifest is written after the image exists and {@link ContentHash} leaves it out. Its
 * other content comes from the configuration alone.
 *
 * <p>The credentials are the image's own test accounts, which the image bakes in, so tests can connect without repeating them. They are no production
 * credentials. MySQL's {@code rootPassword} is written only when the configuration sets it.
 *
 * @param engine the engine of the image
 * @param repository the image repository, without a tag
 * @param credentials the accounts the image creates
 * @param databases the database entries of the image, in the order of the configuration, which the Gradle plugin sorts by name
 */
public record ImageManifest(Engine engine, String repository, ImageCredentials credentials, List<Database> databases)
{

    public static final String FILE = "database-test-image.json";

    public static final int FORMAT_VERSION = 1;

    public ImageManifest
    {
        databases = List.copyOf(databases);
    }

    /**
     * @param name the name of the entry in the configuration, which does not depend on the connection
     * @param schemaName the MySQL database or the PostgreSQL schema, the same in production and in the image
     * @param dataTables the data tables that are no migration history, in the order of the configuration
     * @param historyTables the migration history tables
     */
    public record Database(String name, String schemaName, List<String> dataTables, List<String> historyTables)
    {

        public Database
        {
            dataTables = List.copyOf(dataTables);
            historyTables = List.copyOf(historyTables);
        }
    }

    /** The text of the manifest for the tag, with a line break at the end. */
    public String json(String tag)
    {
        JsonObject root = new JsonObject();
        root.addProperty("formatVersion", FORMAT_VERSION);
        root.addProperty("engine", engine == Engine.MYSQL ? "mysql" : "postgres");
        JsonObject image = new JsonObject();
        image.addProperty("repository", repository);
        image.addProperty("tag", tag);
        root.add("image", image);
        JsonObject accounts = new JsonObject();
        accounts.addProperty("user", credentials.user());
        accounts.addProperty("password", credentials.password());
        accounts.addProperty("database", credentials.database());
        if (engine == Engine.MYSQL && credentials.rootPassword() != null) {
            accounts.addProperty("rootPassword", credentials.rootPassword());
        }
        root.add("credentials", accounts);
        JsonArray entries = new JsonArray();
        for (Database database : databases) {
            JsonObject entry = new JsonObject();
            entry.addProperty("name", database.name());
            entry.addProperty("schemaName", database.schemaName());
            entry.add("dataTables", array(database.dataTables()));
            entry.add("historyTables", array(database.historyTables()));
            entries.add(entry);
        }
        root.add("databases", entries);
        return new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create().toJson(root) + "\n";
    }

    /** Writes the manifest into the working directory, readable by all, as the other files of the directory. */
    public void write(Path directory, String tag)
    {
        Path file = directory.resolve(FILE);
        try {
            Files.writeString(file, json(tag), StandardCharsets.UTF_8);
            if (Files.getFileStore(file).supportsFileAttributeView(PosixFileAttributeView.class)) {
                Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-r--r--"));
            }
        } catch (IOException e) {
            throw new ImageException("Cannot write " + file + ": " + e.getMessage(), e);
        }
    }

    /**
     * Compares the manifest in the working directory with what a build would write. The tag cannot be computed without production, so the manifest's own tag
     * is taken, and compared with every tag that the references hold.
     *
     * @param referencedTags the tags that the references hold now; empty when the image has none
     * @param buildCommand what builds the image, named in the problem of a missing manifest
     * @return one line per problem
     */
    public List<String> differences(Path directory, Set<String> referencedTags, String buildCommand)
    {
        Path file = directory.resolve(FILE);
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
            return List.of(file + " is missing. Run " + buildCommand + " and commit the manifest with the working directory; until then, this check fails");
        }
        String text;
        try {
            text = Files.readString(file, StandardCharsets.UTF_8);
        } catch (IOException e) {
            return List.of("Cannot read " + file + ": " + e.getMessage());
        }
        String tag = tag(text);
        // Compared as JSON, so a release that only formats the manifest differently keeps it valid.
        if (tag == null || !JsonParser.parseString(text).equals(JsonParser.parseString(json(tag)))) {
            return List.of(file + " differs from what the configuration generates; run the build");
        }
        List<String> others = referencedTags.stream().filter(referenced -> !referenced.equals(tag)).toList();
        if (others.isEmpty()) {
            return List.of();
        }
        return List.of(file + " names the tag " + tag + ", but the references hold " + String.join(", ", others) + "; run the build");
    }

    private static @Nullable String tag(String text)
    {
        try {
            JsonElement root = JsonParser.parseString(text);
            if (!root.isJsonObject() || !(root.getAsJsonObject().get("image") instanceof JsonObject image)) {
                return null;
            }
            JsonElement tag = image.get("tag");
            return tag != null && tag.isJsonPrimitive() && tag.getAsJsonPrimitive().isString() ? tag.getAsString() : null;
        } catch (JsonParseException e) {
            return null;
        }
    }

    private static JsonArray array(List<String> values)
    {
        JsonArray array = new JsonArray();
        values.forEach(array::add);
        return array;
    }
}
