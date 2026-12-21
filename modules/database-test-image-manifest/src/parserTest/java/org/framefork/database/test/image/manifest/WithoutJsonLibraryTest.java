package org.framefork.database.test.image.manifest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.framefork.database.test.image.manifest.internal.JsonDocuments;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/** The suite without a JSON library: every document of the other suites fails the same way, with a message that names what to add. */
class WithoutJsonLibraryTest
{

    private static final String NO_LIBRARY = ": the reader needs a JSON library on the class path and found none; add one of com.fasterxml.jackson.core:jackson-databind,"
        + " tools.jackson.core:jackson-databind, com.google.code.gson:gson (on the module path, also resolve its module, for example with --add-modules)";

    @TempDir
    Path temp;

    static List<String> documents()
    {
        List<String> documents = new ArrayList<>(List.of(ManifestDocuments.MYSQL, ManifestDocuments.MYSQL_WITH_ROOT_PASSWORD, ManifestDocuments.POSTGRES,
            ManifestDocuments.ESCAPES, ManifestDocuments.UNKNOWN_FIELDS, ManifestDocuments.without("tag")));
        documents.addAll(ManifestDocuments.MALFORMED);
        return documents;
    }

    @Test
    void theSuiteHasNoJsonLibrary()
    {
        for (List<String> probe : ManifestDocuments.PROBES) {
            assertThatThrownBy(() -> Class.forName(probe.get(1), false, WithoutJsonLibraryTest.class.getClassLoader())).as(probe.get(0))
                .isInstanceOf(ClassNotFoundException.class);
        }
        assertThat(JsonDocuments.libraryName()).isEmpty();
    }

    @ParameterizedTest
    @MethodSource("documents")
    void parseNamesTheLibrariesToAdd(String document)
    {
        assertThatThrownBy(() -> DatabaseTestImageManifest.parse(document))
            .isExactlyInstanceOf(ManifestException.class)
            .hasMessage("The manifest" + NO_LIBRARY);
    }

    @Test
    void loadAndLocateNameTheLibrariesToAdd() throws IOException
    {
        Path file = Files.writeString(Files.createDirectories(temp.resolve("src/test/docker/shop")).resolve(DatabaseTestImageManifest.FILE_NAME), ManifestDocuments.MYSQL);

        assertThatThrownBy(() -> DatabaseTestImageManifest.load(file.getParent()))
            .isExactlyInstanceOf(ManifestException.class)
            .hasMessage(file + NO_LIBRARY);
        assertThatThrownBy(() -> DatabaseTestImageManifest.locate("src/test/docker/shop", temp.resolve("src")))
            .isExactlyInstanceOf(ManifestException.class)
            .hasMessage(file + NO_LIBRARY);
        assertThatThrownBy(() -> DatabaseTestImageManifest.locate("src/parserTest/fixtures/shop"))
            .isExactlyInstanceOf(ManifestException.class)
            .hasMessage(Path.of("src/parserTest/fixtures/shop").toAbsolutePath().resolve(DatabaseTestImageManifest.FILE_NAME) + NO_LIBRARY);
    }
}
