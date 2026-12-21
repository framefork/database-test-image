package org.framefork.database.test.image.manifest.internal;

import java.security.CodeSource;
import java.util.List;
import java.util.Optional;
import org.jspecify.annotations.Nullable;

/**
 * Binds JSON to a record with the first library it finds on the class path of this module: Jackson 2, Jackson 3, Gson.
 *
 * <p>The libraries are optional, so each one's adapter is a class of its own, which names the library's classes and is created only after
 * {@link Class#forName} has found the library. A missing library therefore never loads its adapter, and never ends in a {@link NoClassDefFoundError}. A
 * library too old for its adapter fails with a {@link LinkageError} or an {@link IllegalStateException} when the adapter is created, and the next library
 * is tried. The choice, with the jar of the library, is logged once at {@link System.Logger.Level#DEBUG} through {@link System#getLogger}.
 */
public final class JsonDocuments
{

    private static final System.Logger LOGGER = System.getLogger(JsonDocuments.class.getName());

    private static final List<Library> LIBRARIES = List.of(
        new Library("jackson2", "com.fasterxml.jackson.databind.ObjectMapper", "com.fasterxml.jackson.core:jackson-databind"),
        new Library("jackson3", "tools.jackson.databind.ObjectMapper", "tools.jackson.core:jackson-databind"),
        new Library("gson", "com.google.gson.Strictness", "com.google.code.gson:gson"));

    private JsonDocuments()
    {
    }

    /**
     * Binds the JSON text to the type, through its canonical constructor when it is a record. Unknown fields are ignored, an enum constant matches its name
     * in any case, and an unknown one is {@code null}.
     *
     * @return the instance, or {@code null} when the text is JSON's {@code null}
     * @throws JsonReadException when the text is no valid JSON, or does not fit the type; the cause holds what the type's constructor threw
     * @throws NoJsonLibraryException when no supported JSON library is on the class path
     */
    public static <T> @Nullable T read(String text, Class<T> type)
    {
        return Detected.BACKEND.orElseThrow(NoJsonLibraryException::new).read(text, type);
    }

    /** The name of the library {@link #read} uses, such as {@code gson}, or empty when there is none. */
    public static Optional<String> libraryName()
    {
        return Detected.BACKEND.map(JsonBackend::name);
    }

    /** The artifacts of the supported libraries, in the order they are looked for, for the message of a reader that found none. */
    public static List<String> supportedArtifacts()
    {
        return LIBRARIES.stream().map(Library::artifact).toList();
    }

    /** Holds the backend, found once, when {@link #read} first needs it. */
    private static final class Detected
    {

        static final Optional<JsonBackend> BACKEND = detect();

        private static Optional<JsonBackend> detect()
        {
            for (Library library : LIBRARIES) {
                if (!present(library.probeClass())) {
                    continue;
                }
                try {
                    JsonBackend backend = create(library.name());
                    LOGGER.log(System.Logger.Level.DEBUG, () -> "Reading database-test-image manifests with " + library.artifact() + " from " + location(library.probeClass()));
                    return Optional.of(backend);
                } catch (LinkageError | IllegalStateException e) {
                    // A version of the library too old for its adapter, such as a Jackson 2 that cannot bind records; the next one may do.
                }
            }
            LOGGER.log(System.Logger.Level.DEBUG, "No JSON library for database-test-image manifests on the class path");
            return Optional.empty();
        }

        /** The jar or directory the class was loaded from, for the debug log. */
        private static String location(String className)
        {
            try {
                CodeSource source = Class.forName(className, false, JsonDocuments.class.getClassLoader()).getProtectionDomain().getCodeSource();
                return source != null && source.getLocation() != null ? source.getLocation().toString() : "(unknown location)";
            } catch (ClassNotFoundException | LinkageError | SecurityException e) {
                return "(unknown location)";
            }
        }

        private static boolean present(String className)
        {
            try {
                Class.forName(className, false, JsonDocuments.class.getClassLoader());
                return true;
            } catch (ClassNotFoundException | LinkageError e) {
                return false;
            }
        }

        /** Each {@code new} names its adapter only here, and runs only for the library that was found. */
        private static JsonBackend create(String name)
        {
            return switch (name) {
                case "jackson2" -> new Jackson2Backend();
                case "jackson3" -> new Jackson3Backend();
                case "gson" -> new GsonBackend();
                default -> throw new IllegalArgumentException("Unknown JSON library " + name);
            };
        }
    }

    private record Library(String name, String probeClass, String artifact)
    {
    }
}
