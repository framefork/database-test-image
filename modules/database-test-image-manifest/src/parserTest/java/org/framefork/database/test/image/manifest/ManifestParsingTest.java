package org.framefork.database.test.image.manifest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import org.framefork.database.test.image.manifest.internal.JsonDocuments;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.FieldSource;
import org.junit.jupiter.params.provider.ValueSource;

/** The cases that every suite with a JSON library runs, each with only that library on its class path. */
class ManifestParsingTest
{

    @TempDir
    Path temp;

    @Test
    void theSuiteHasOnlyItsOwnJsonLibrary()
    {
        String expected = Objects.requireNonNull(System.getProperty(ManifestDocuments.EXPECTED_LIBRARY), ManifestDocuments.EXPECTED_LIBRARY);
        for (List<String> probe : ManifestDocuments.PROBES) {
            assertThat(present(probe.get(1))).as(probe.get(0)).isEqualTo(probe.get(0).equals(expected));
        }
        assertThat(JsonDocuments.libraryName()).contains(expected);
    }

    @Test
    void aMySqlManifestWithoutARootPassword()
    {
        DatabaseTestImageManifest manifest = DatabaseTestImageManifest.parse(ManifestDocuments.MYSQL);

        assertThat(manifest.engine()).isEqualTo(Engine.MYSQL);
        assertThat(manifest.image()).isEqualTo(new Image("registry.example.com/team/shop-mysql", "202612181000-3f9a0c41b2de"));
        assertThat(manifest.image().reference()).isEqualTo("registry.example.com/team/shop-mysql:202612181000-3f9a0c41b2de");
        assertThat(manifest.credentials()).isEqualTo(new Credentials("test", "test", "shop", null));
        assertThat(manifest.credentials().effectiveRootPassword()).isEqualTo("test");
        assertThat(manifest.databases()).containsExactly(
            new Database("shop", "shop", List.of("countries", "currencies"), List.of("flyway_schema_history")),
            new Database("tenant", "tenant_a", List.of(), List.of("flyway_schema_history")));
        assertThat(manifest.database("tenant").schemaName()).isEqualTo("tenant_a");
    }

    @Test
    void aMySqlManifestWithARootPassword()
    {
        DatabaseTestImageManifest manifest = DatabaseTestImageManifest.parse(ManifestDocuments.MYSQL_WITH_ROOT_PASSWORD);

        assertThat(manifest.credentials()).isEqualTo(new Credentials("app", "app-secret", "shop", "root-secret"));
        assertThat(manifest.credentials().effectiveRootPassword()).isEqualTo("root-secret");
        assertThat(manifest.databases()).isEmpty();
    }

    @Test
    void aPostgresManifest()
    {
        DatabaseTestImageManifest manifest = DatabaseTestImageManifest.parse(ManifestDocuments.POSTGRES);

        assertThat(manifest.engine()).isEqualTo(Engine.POSTGRES);
        assertThat(manifest.image().reference()).isEqualTo("registry.example.com:5000/team/shop-postgres:202612181000-3f9a0c41b2de");
        assertThat(manifest.credentials()).isEqualTo(new Credentials("test", "test", "shop", null));
        assertThat(manifest.database("app")).isEqualTo(new Database("app", "app", List.of("currencies"), List.of("flyway_schema_history", "schema_version")));
    }

    @Test
    void escapesAndCharactersBeyondAsciiAreReadAsGsonWroteThem()
    {
        Credentials credentials = DatabaseTestImageManifest.parse(ManifestDocuments.ESCAPES).credentials();

        assertThat(credentials.user()).isEqualTo(ManifestDocuments.ESCAPED_USER);
        assertThat(credentials.password()).isEqualTo(ManifestDocuments.NON_ASCII_PASSWORD);
        assertThat(credentials.database()).isEqualTo(ManifestDocuments.UNICODE_ESCAPED_DATABASE);
        assertThat(credentials.rootPassword()).isEmpty();
    }

    @Test
    void unknownFieldsOfEveryTypeAreIgnored()
    {
        DatabaseTestImageManifest manifest = DatabaseTestImageManifest.parse(ManifestDocuments.UNKNOWN_FIELDS);

        assertThat(manifest.credentials()).isEqualTo(new Credentials("test", "test", "shop", null));
        assertThat(manifest.databases()).containsExactly(new Database("shop", "shop", List.of("countries", "currencies"), List.of("flyway_schema_history")));
    }

    @ParameterizedTest
    @ValueSource(strings = {"2", "0", "-1", "1.5", "1e3", "100000000000000000000", "\"2\""})
    void anUnknownFormatVersionIsRefused(String version)
    {
        // The reader refuses the whole numbers that are not 1; a library refuses what is no int with its own message, which names the field.
        assertThatThrownBy(() -> DatabaseTestImageManifest.parse(ManifestDocuments.MYSQL.replace("\"formatVersion\": 1", "\"formatVersion\": " + version)))
            .isInstanceOf(ManifestException.class)
            .hasMessageStartingWith("The manifest")
            .hasMessageContaining("formatVersion");
    }

    @Test
    void theFormatVersionIsCheckedBeforeAnyOtherField()
    {
        assertThatThrownBy(() -> DatabaseTestImageManifest.parse("{\"formatVersion\": 2, \"engine\": \"oracle\"}"))
            .isInstanceOf(ManifestException.class)
            .hasMessage("The manifest: formatVersion 2 is unknown to this reader, which reads version 1; read it with the database-test-image-manifest of the"
                + " database-test-image release that wrote it");
    }

    @ParameterizedTest
    @ValueSource(strings = {"formatVersion", "engine", "image", "repository", "tag", "credentials", "user", "password", "database", "databases", "name", "schemaName",
        "dataTables", "historyTables"})
    void aMissingFieldIsNamed(String field)
    {
        assertThatThrownBy(() -> DatabaseTestImageManifest.parse(ManifestDocuments.without(field)))
            .isInstanceOf(ManifestException.class)
            .hasMessageStartingWith("The manifest: ")
            .hasMessageContaining(field)
            .hasMessageContaining(" is missing");
    }

    @Test
    void theEngineMatchesInAnyCase()
    {
        assertThat(DatabaseTestImageManifest.parse(ManifestDocuments.MYSQL.replace("\"engine\": \"mysql\"", "\"engine\": \"MySQL\"")).engine()).isEqualTo(Engine.MYSQL);
    }

    @Test
    void anUnknownEngineOrANullFieldIsRefused()
    {
        assertThatThrownBy(() -> DatabaseTestImageManifest.parse(ManifestDocuments.MYSQL.replace("\"engine\": \"mysql\"", "\"engine\": \"oracle\"")))
            .isInstanceOf(ManifestException.class)
            .hasMessage("The manifest: engine is missing, or none of mysql, postgres");
        assertThatThrownBy(() -> DatabaseTestImageManifest.parse(ManifestDocuments.MYSQL.replace("\"user\": \"test\"", "\"user\": null")))
            .isInstanceOf(ManifestException.class)
            .hasMessage("The manifest: credentials.user is missing");
        assertThatThrownBy(() -> DatabaseTestImageManifest.parse(ManifestDocuments.MYSQL.replace("\"countries\"", "null")))
            .isInstanceOf(ManifestException.class)
            .hasMessage("The manifest: databases[].dataTables holds a null");
    }

    @Test
    void aFieldOfTheWrongStructureIsRefused()
    {
        assertThatThrownBy(() -> DatabaseTestImageManifest.parse(ManifestDocuments.MYSQL.replace("\"databases\": [", "\"databases\": [true,")))
            .isInstanceOf(ManifestException.class)
            .hasMessageContaining("databases");
        assertThatThrownBy(() -> DatabaseTestImageManifest.parse(ManifestDocuments.MYSQL.replace("\"image\": {", "\"image\": [], \"unused\": {")))
            .isInstanceOf(ManifestException.class)
            .hasMessageContaining("image");
    }

    @ParameterizedTest
    @ValueSource(strings = {"[]", "1", "\"manifest\"", "null", "true", "{}"})
    void aDocumentThatIsNoManifestIsRefused(String document)
    {
        assertThatThrownBy(() -> DatabaseTestImageManifest.parse(document))
            .isInstanceOf(ManifestException.class)
            .hasMessageStartingWith("The manifest");
    }

    @ParameterizedTest
    @FieldSource("org.framefork.database.test.image.manifest.ManifestDocuments#MALFORMED")
    void malformedJsonIsRefused(String text)
    {
        assertThatThrownBy(() -> DatabaseTestImageManifest.parse(text))
            .isInstanceOf(ManifestException.class)
            .hasMessageStartingWith("The manifest is no valid manifest: ");
    }

    @Test
    void loadTakesTheManifestOrItsDirectory() throws IOException
    {
        Path file = Files.writeString(Files.createDirectories(temp.resolve("src/test/docker/shop")).resolve(DatabaseTestImageManifest.FILE_NAME), ManifestDocuments.POSTGRES);

        assertThat(DatabaseTestImageManifest.load(file)).isEqualTo(DatabaseTestImageManifest.parse(ManifestDocuments.POSTGRES));
        assertThat(DatabaseTestImageManifest.load(file.getParent())).isEqualTo(DatabaseTestImageManifest.parse(ManifestDocuments.POSTGRES));
    }

    @Test
    void loadNamesThePathItTried() throws IOException
    {
        Path directory = Files.createDirectories(temp.resolve("image"));

        assertThatThrownBy(() -> DatabaseTestImageManifest.load(directory))
            .isInstanceOf(ManifestException.class)
            .hasMessage("There is no manifest at " + directory.resolve(DatabaseTestImageManifest.FILE_NAME));
        assertThatThrownBy(() -> DatabaseTestImageManifest.load(temp.resolve("missing.json")))
            .isInstanceOf(ManifestException.class)
            .hasMessage("There is no manifest at " + temp.resolve("missing.json"));
    }

    @Test
    void loadNamesTheFileOfABrokenManifest() throws IOException
    {
        Path file = Files.writeString(temp.resolve(DatabaseTestImageManifest.FILE_NAME), ManifestDocuments.without("tag"));

        assertThatThrownBy(() -> DatabaseTestImageManifest.load(temp))
            .isInstanceOf(ManifestException.class)
            .hasMessage(file + ": image.tag is missing");
        Files.writeString(file, "{");
        assertThatThrownBy(() -> DatabaseTestImageManifest.load(temp))
            .isInstanceOf(ManifestException.class)
            .hasMessageStartingWith(file + " is no valid manifest: ");
    }

    @Test
    void locateWalksUpToTheDirectoryThatHoldsThePath() throws IOException
    {
        Files.writeString(Files.createDirectories(temp.resolve("src/test/docker/shop")).resolve(DatabaseTestImageManifest.FILE_NAME), ManifestDocuments.POSTGRES);
        Path start = Files.createDirectories(temp.resolve("build/test-home"));

        assertThat(DatabaseTestImageManifest.locate("src/test/docker/shop", start)).isEqualTo(DatabaseTestImageManifest.parse(ManifestDocuments.POSTGRES));
        assertThat(DatabaseTestImageManifest.locate("src/test/docker/shop/" + DatabaseTestImageManifest.FILE_NAME, temp))
            .isEqualTo(DatabaseTestImageManifest.parse(ManifestDocuments.POSTGRES));
    }

    @Test
    void locateNamesEveryPathItTried() throws IOException
    {
        Path start = Files.createDirectories(temp.resolve("a/b"));

        assertThatThrownBy(() -> DatabaseTestImageManifest.locate("src/test/docker/nothing-here-" + temp.getFileName(), start))
            .isInstanceOf(ManifestException.class)
            .hasMessageStartingWith("Neither " + start + " nor any of its parents holds a manifest at src/test/docker/nothing-here-" + temp.getFileName() + "; tried "
                + start.resolve("src/test/docker/nothing-here-" + temp.getFileName()) + ", " + temp.resolve("a/src/test/docker/nothing-here-" + temp.getFileName())
                + ", " + temp.resolve("src/test/docker/nothing-here-" + temp.getFileName()) + ", ")
            .hasMessageEndingWith(", " + Path.of("/").resolve("src/test/docker/nothing-here-" + temp.getFileName()));
        Path empty = Files.createDirectories(temp.resolve("a/src/test/docker/shop"));
        assertThatThrownBy(() -> DatabaseTestImageManifest.locate("src/test/docker/shop", start))
            .isInstanceOf(ManifestException.class)
            .hasMessageContaining("; tried " + start.resolve("src/test/docker/shop") + ", " + empty.resolve(DatabaseTestImageManifest.FILE_NAME) + ", "
                + temp.resolve("src/test/docker/shop") + ", ");
        assertThatThrownBy(() -> DatabaseTestImageManifest.locate(temp.toString()))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining(" is absolute");
    }

    @Test
    void locateWalksPastADirectoryThatHasThePathButNoManifest() throws IOException
    {
        Files.writeString(Files.createDirectories(temp.resolve("src/test/docker/shop")).resolve(DatabaseTestImageManifest.FILE_NAME), ManifestDocuments.POSTGRES);
        Files.createDirectories(temp.resolve("sub/src/test/docker/shop"));
        Path start = Files.createDirectories(temp.resolve("sub/deeper"));

        assertThat(DatabaseTestImageManifest.locate("src/test/docker/shop", start)).isEqualTo(DatabaseTestImageManifest.parse(ManifestDocuments.POSTGRES));
    }

    @Test
    void locateStartsInTheCurrentDirectory()
    {
        // Gradle runs the tests in the module's directory, which holds this fixture.
        DatabaseTestImageManifest manifest = DatabaseTestImageManifest.locate("src/parserTest/fixtures/shop");

        assertThat(manifest.image().reference()).isEqualTo("registry.example.com/team/shop-postgres:202612181000-3f9a0c41b2de");
        assertThat(manifest.database("app").dataTables()).containsExactly("currencies");
    }

    @Test
    void locateOfAnImageReadsTheManifestThatItsSystemPropertyNames() throws IOException
    {
        Path manifest = Files.writeString(Files.createDirectories(temp.resolve("elsewhere")).resolve(DatabaseTestImageManifest.FILE_NAME), ManifestDocuments.POSTGRES);
        String image = uniqueImage();
        // The relative path finds another manifest, which the property overrides.
        Files.writeString(Files.createDirectories(temp.resolve("src/test/docker/shop")).resolve(DatabaseTestImageManifest.FILE_NAME), ManifestDocuments.MYSQL);

        withSystemProperty(DatabaseTestImageManifest.SYSTEM_PROPERTY_PREFIX + image, manifest.toString(), () -> {
            assertThat(DatabaseTestImageManifest.locate(image, "src/test/docker/shop", temp)).isEqualTo(DatabaseTestImageManifest.parse(ManifestDocuments.POSTGRES));
            assertThat(DatabaseTestImageManifest.locate(image, "src/test/docker/nothing-here")).isEqualTo(DatabaseTestImageManifest.parse(ManifestDocuments.POSTGRES));
        });
    }

    @Test
    void locateOfAnImageWithoutItsSystemPropertyWalksUp() throws IOException
    {
        Files.writeString(Files.createDirectories(temp.resolve("src/test/docker/shop")).resolve(DatabaseTestImageManifest.FILE_NAME), ManifestDocuments.POSTGRES);
        Path start = Files.createDirectories(temp.resolve("build/test-home"));
        String image = uniqueImage();

        assertThat(DatabaseTestImageManifest.locate(image, "src/test/docker/shop", start)).isEqualTo(DatabaseTestImageManifest.parse(ManifestDocuments.POSTGRES));
        assertThat(DatabaseTestImageManifest.locate(image, "src/parserTest/fixtures/shop").image().reference())
            .isEqualTo("registry.example.com/team/shop-postgres:202612181000-3f9a0c41b2de");
        assertThatThrownBy(() -> DatabaseTestImageManifest.locate(image, "src/test/docker/nothing-here", start))
            .isInstanceOf(ManifestException.class)
            .hasMessageStartingWith("Neither " + start + " nor any of its parents holds a manifest at src/test/docker/nothing-here; tried ")
            .hasMessageEndingWith("; the system property " + DatabaseTestImageManifest.SYSTEM_PROPERTY_PREFIX + image
                + " is not set, which the Gradle plugin sets on the test tasks of the project that has the image");

        // A manifest that the walk finds but cannot read fails with the reader's message alone.
        Path broken = Files.writeString(Files.createDirectories(temp.resolve("src/test/docker/broken")).resolve(DatabaseTestImageManifest.FILE_NAME), "{");
        assertThatThrownBy(() -> DatabaseTestImageManifest.locate(image, "src/test/docker/broken", start))
            .isInstanceOf(ManifestException.class)
            .hasMessageStartingWith(broken + " is no valid manifest: ")
            .hasMessageNotContaining("system property");
    }

    @Test
    void aSystemPropertyThatNamesNoManifestFailsEvenWhereTheRelativePathHasOne() throws IOException
    {
        Files.writeString(Files.createDirectories(temp.resolve("src/test/docker/shop")).resolve(DatabaseTestImageManifest.FILE_NAME), ManifestDocuments.POSTGRES);
        Path missing = temp.resolve("missing").resolve(DatabaseTestImageManifest.FILE_NAME);
        String image = uniqueImage();
        String property = DatabaseTestImageManifest.SYSTEM_PROPERTY_PREFIX + image;

        withSystemProperty(property, missing.toString(), () -> {
            assertThatThrownBy(() -> DatabaseTestImageManifest.locate(image, "src/test/docker/shop", temp))
                .isInstanceOf(ManifestException.class)
                .hasMessage("The system property " + property + " names " + missing + ": There is no manifest at " + missing);
            assertThatThrownBy(() -> DatabaseTestImageManifest.locate(image, temp.toString()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining(" is absolute");
        });
    }

    /** A name of its own per test, so no test sees the property of another. */
    private String uniqueImage()
    {
        return "image" + Integer.toUnsignedString(temp.hashCode());
    }

    private static void withSystemProperty(String name, String value, Runnable action)
    {
        System.setProperty(name, value);
        try {
            action.run();
        } finally {
            System.clearProperty(name);
        }
    }

    @Test
    void theListsAreUnmodifiable()
    {
        DatabaseTestImageManifest manifest = DatabaseTestImageManifest.parse(ManifestDocuments.MYSQL);

        assertThatThrownBy(() -> manifest.databases().clear()).isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> manifest.database("shop").dataTables().clear()).isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> manifest.database("shop").historyTables().clear()).isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void anUnknownDatabaseEntryNamesTheKnownOnes()
    {
        assertThatThrownBy(() -> DatabaseTestImageManifest.parse(ManifestDocuments.MYSQL).database("shop_a"))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessage("The manifest has no database entry named shop_a; it has shop, tenant");
    }

    @Test
    void theCredentialsHideThePasswords()
    {
        assertThat(DatabaseTestImageManifest.parse(ManifestDocuments.MYSQL_WITH_ROOT_PASSWORD).toString())
            .contains("user=app", "password=(hidden)", "rootPassword=(hidden)")
            .doesNotContain("app-secret", "root-secret");
        assertThat(DatabaseTestImageManifest.parse(ManifestDocuments.MYSQL).credentials()).hasToString(
            "Credentials[user=test, password=(hidden), database=shop, rootPassword=(none)]");
    }

    @Test
    void theManifestSurvivesJavaSerialization() throws IOException, ClassNotFoundException
    {
        DatabaseTestImageManifest manifest = DatabaseTestImageManifest.parse(ManifestDocuments.MYSQL_WITH_ROOT_PASSWORD.replace("\"databases\": []",
            "\"databases\": [{\"name\": \"shop\", \"schemaName\": \"shop\", \"dataTables\": [\"currencies\"], \"historyTables\": []}]"));
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ObjectOutputStream output = new ObjectOutputStream(bytes)) {
            output.writeObject(manifest);
        }
        try (ObjectInputStream input = new ObjectInputStream(new ByteArrayInputStream(bytes.toByteArray()))) {
            assertThat(input.readObject()).isEqualTo(manifest);
        }
    }

    private static boolean present(String className)
    {
        try {
            Class.forName(className, false, ManifestParsingTest.class.getClassLoader());
            return true;
        } catch (ClassNotFoundException e) {
            return false;
        }
    }
}
