package org.framefork.database.test.image.internal.image;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.nio.file.Path;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.framefork.database.test.image.internal.connection.Engine;
import org.junit.jupiter.api.Test;

/**
 * Guards {@link ImageFiles#BAKE_PROCEDURE_VERSION}. The content hash holds the version instead of the generated Dockerfile and scripts, so a change to what
 * they do without a raised version would let a build reuse an image that the old files baked. The fingerprint covers the generated files of both engines
 * in both bake modes, and of a custom Dockerfile with parser directives, without their comment lines but the parser directives, so a reworded comment
 * passes and any other change fails until the version is raised or the fingerprint of the current version is replaced.
 */
class BakeProcedureTest
{

    private static final Pattern PARSER_DIRECTIVE = Pattern.compile("#\\s*[a-zA-Z]+\\s*=.*");

    /** The fingerprint of the generated files of each bake procedure version; earlier versions stay as history. */
    private static final Map<Integer, String> FINGERPRINTS = Map.of(
        1, "41d358d27c4c996d035c66f9273a28283750c5b840c0e4de021952a94f71630a"
    );

    /** A custom Dockerfile with parser directives, which the generated Dockerfile keeps on top and extends with its own check. */
    private static final String CUSTOM_DOCKERFILE = """
        # syntax=docker/dockerfile:1
        # check=error=true
        FROM postgres:18.7
        RUN echo custom
        """;

    @Test
    void theGeneratedFilesMatchTheFingerprintOfTheBakeProcedureVersion() throws NoSuchAlgorithmException
    {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        for (Engine engine : List.of(Engine.MYSQL, Engine.POSTGRESQL)) {
            for (BakeMode bake : BakeMode.values()) {
                ImageSpec spec = new ImageSpec(engine, engine == Engine.MYSQL ? "mysql:8.4.10" : "postgres:18.7", null, List.of("linux/amd64", "linux/arm64"), bake,
                    new ImageCredentials("test", "test", "shop", null), List.of(), List.of());
                update(digest, engine + "/" + bake, WorkingDirectory.buildFiles(spec, null, "settings"));
            }
        }
        ImageSpec custom = new ImageSpec(Engine.POSTGRESQL, null, Path.of("Dockerfile"), List.of("linux/amd64"), BakeMode.DATA_DIR,
            new ImageCredentials("test", "test", "shop", null), List.of(), List.of());
        update(digest, "custom", WorkingDirectory.buildFiles(custom, CUSTOM_DOCKERFILE, "settings"));
        String fingerprint = HexFormat.of().formatHex(digest.digest());
        int version = ImageFiles.BAKE_PROCEDURE_VERSION;

        assertThat(fingerprint)
            .as("The generated files changed beyond their comments, to the fingerprint %s. If what an image holds or does changed, raise"
                + " ImageFiles.BAKE_PROCEDURE_VERSION to %d and add the fingerprint for it here. If not, replace the fingerprint of version %d and say why in the"
                + " commit.", fingerprint, version + 1, version)
            .isEqualTo(FINGERPRINTS.get(version));
    }

    private static void update(MessageDigest digest, String variant, Map<String, String> files)
    {
        files.forEach((name, text) -> {
            if (!name.equals(WorkingDirectory.MARKER) && !name.equals(".gitignore")) {
                digest.update((variant + "/" + name + "\0" + withoutComments(text) + "\0").getBytes(StandardCharsets.UTF_8));
            }
        });
    }

    /**
     * The text without its comment lines and without trailing spaces. The shebang stays, and so do the parser directives at the top of a Dockerfile, such as
     * {@code # check=}, which change the build.
     */
    private static String withoutComments(String text)
    {
        List<String> kept = new ArrayList<>();
        boolean top = true;
        for (String line : text.lines().toList()) {
            top = top && PARSER_DIRECTIVE.matcher(line).matches();
            if (top || line.startsWith("#!") || !line.strip().startsWith("#")) {
                kept.add(line.stripTrailing());
            }
        }
        return String.join("\n", kept);
    }
}
