package org.framefork.database.test.image.internal.image;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.framefork.database.test.image.internal.connection.Engine;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ContentHashTest
{

    private static final ImageCredentials CREDENTIALS = new ImageCredentials("test", "test", "shop", null);

    private static final GeneratedScripts SCRIPTS = new GeneratedScripts("-- schema", "-- data", "-- triggers");

    @TempDir
    Path temp;

    @Test
    void rewritingTheSameContentKeepsTheHash() throws IOException
    {
        Path before = Files.writeString(temp.resolve("before.sql"), "SELECT 1;");
        ImageSpec spec = spec("mysql:8.4.10", List.of("linux/amd64", "linux/arm64"), BakeMode.DATA_DIR, CREDENTIALS, List.of(before));
        Path directory = temp.resolve("image");

        WorkingDirectory.write(directory, spec, SCRIPTS);
        String first = ContentHash.of(directory);
        Files.writeString(directory.resolve(WorkingDirectory.MARKER), "changed marker");
        assertThat(ContentHash.of(directory)).isEqualTo(first);
        WorkingDirectory.write(directory, spec, SCRIPTS);

        assertThat(ContentHash.of(directory)).isEqualTo(first).hasSize(12).matches("[0-9a-f]{12}");
    }

    /** The manifest names the tag, which holds the hash, so the manifest cannot be part of it. */
    @Test
    void theManifestDoesNotChangeTheHash() throws IOException
    {
        ImageSpec spec = spec("mysql:8.4.10", List.of("linux/amd64"), BakeMode.DATA_DIR, CREDENTIALS, List.of());
        Path directory = temp.resolve("image");
        WorkingDirectory.write(directory, spec, SCRIPTS);
        String hash = ContentHash.of(directory);

        new ImageManifest(Engine.MYSQL, "registry.example.com/team/shop-mysql", CREDENTIALS, List.of()).write(directory, ContentHash.tag(Instant.EPOCH, hash));

        assertThat(ContentHash.of(directory)).isEqualTo(hash);
    }

    @Test
    void everyInputChangesTheHash() throws IOException
    {
        Path before = Files.writeString(temp.resolve("before.sql"), "SELECT 1;");
        Path changedBefore = Files.writeString(temp.resolve("before2.sql"), "SELECT 2;");
        List<String> platforms = List.of("linux/amd64", "linux/arm64");
        record Variant(String name, ImageSpec spec, GeneratedScripts scripts)
        {
        }
        List<Variant> variants = new ArrayList<>(List.of(
            new Variant("original", spec("mysql:8.4.10", platforms, BakeMode.DATA_DIR, CREDENTIALS, List.of(before)), SCRIPTS),
            new Variant("base", spec("mysql:9.7.4", platforms, BakeMode.DATA_DIR, CREDENTIALS, List.of(before)), SCRIPTS),
            new Variant("platforms", spec("mysql:8.4.10", List.of("linux/amd64"), BakeMode.DATA_DIR, CREDENTIALS, List.of(before)), SCRIPTS),
            new Variant("bake", spec("mysql:8.4.10", platforms, BakeMode.INIT_SCRIPTS, CREDENTIALS, List.of(before)), SCRIPTS),
            new Variant("user", spec("mysql:8.4.10", platforms, BakeMode.DATA_DIR, new ImageCredentials("other", "test", "shop", null), List.of(before)), SCRIPTS),
            new Variant("password", spec("mysql:8.4.10", platforms, BakeMode.DATA_DIR, new ImageCredentials("test", "other", "shop", null), List.of(before)), SCRIPTS),
            new Variant("database", spec("mysql:8.4.10", platforms, BakeMode.DATA_DIR, new ImageCredentials("test", "test", "other", null), List.of(before)), SCRIPTS),
            new Variant("root", spec("mysql:8.4.10", platforms, BakeMode.DATA_DIR, new ImageCredentials("test", "test", "shop", "root"), List.of(before)), SCRIPTS),
            new Variant("before", spec("mysql:8.4.10", platforms, BakeMode.DATA_DIR, CREDENTIALS, List.of(changedBefore)), SCRIPTS),
            new Variant("schema", spec("mysql:8.4.10", platforms, BakeMode.DATA_DIR, CREDENTIALS, List.of(before)), new GeneratedScripts("-- other", "-- data", "-- triggers")),
            new Variant("data", spec("mysql:8.4.10", platforms, BakeMode.DATA_DIR, CREDENTIALS, List.of(before)), new GeneratedScripts("-- schema", null, "-- triggers")),
            new Variant("triggers", spec("mysql:8.4.10", platforms, BakeMode.DATA_DIR, CREDENTIALS, List.of(before)), new GeneratedScripts("-- schema", "-- data", "-- x"))));

        Set<String> hashes = new HashSet<>();
        Path directory = temp.resolve("image");
        for (Variant variant : variants) {
            WorkingDirectory.write(directory, variant.spec(), variant.scripts());
            assertThat(hashes.add(ContentHash.of(directory))).as(variant.name()).isTrue();
        }
    }

    @Test
    void aWorkingDirectoryBehindASymbolicLinkHashesItsContent() throws IOException
    {
        Path directory = temp.resolve("image");
        WorkingDirectory.write(directory, spec("mysql:8.4.10", List.of("linux/amd64"), BakeMode.DATA_DIR, CREDENTIALS, List.of()), SCRIPTS);
        Path link = Files.createSymbolicLink(temp.resolve("link"), directory);
        String real = ContentHash.of(directory);

        assertThat(ContentHash.of(link)).isEqualTo(real);
        WorkingDirectory.write(link, spec("mysql:8.4.10", List.of("linux/amd64"), BakeMode.DATA_DIR, CREDENTIALS, List.of()), new GeneratedScripts("-- x", null, null));
        assertThat(ContentHash.of(link)).isNotEqualTo(real);
    }

    @Test
    void aDirectoryWithoutADockerfileHasNoHash() throws IOException
    {
        Path empty = Files.createDirectories(temp.resolve("empty"));
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> ContentHash.of(empty))
            .isInstanceOf(ImageException.class)
            .hasMessage("The working directory " + empty + " holds no Dockerfile, so its content cannot name an image");
    }

    @Test
    void theTagStartsWithTheBuildStartInUtc()
    {
        assertThat(ContentHash.tag(Instant.parse("2026-09-30T14:05:59Z"), "0123456789ab")).isEqualTo("202609301405-0123456789ab");
    }

    private static ImageSpec spec(String base, List<String> platforms, BakeMode bake, ImageCredentials credentials, List<Path> before)
    {
        return new ImageSpec(Engine.MYSQL, base, null, platforms, bake, credentials, before, List.of());
    }
}
