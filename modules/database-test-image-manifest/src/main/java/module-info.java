/**
 * Reads the manifest {@code database-test-image.json} that database-test-image writes into the working directory of each test image.
 *
 * <p>{@code org.framefork.database.test.image.manifest} holds the reader and the records it returns. Every other package is internal.
 *
 * <p>The module brings no JSON library. It binds the manifest with the first one it finds at run time, in this order: Jackson 2, Jackson 3, Gson.
 * The Gradle plugin brings Gson onto the build script class path. On the module path, the library's module must be resolved, for example by
 * {@code --add-modules}, because these {@code requires} are static.
 */
module org.framefork.database.test.image.manifest {
    requires transitive org.jspecify;
    requires static com.fasterxml.jackson.databind;
    requires static tools.jackson.databind;
    requires static com.google.gson;

    exports org.framefork.database.test.image.manifest;
}
