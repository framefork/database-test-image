package org.framefork.database.test.image.internal.image;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assumptions.assumeThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.stream.Stream;
import org.framefork.database.test.image.internal.connection.Engine;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class WorkingDirectoryTest
{

    @TempDir
    Path temp;

    @Test
    void writesTheLayoutOfADataDirImage() throws IOException
    {
        Path before1 = write("sql/00-create-users.sql", "CREATE USER x;");
        Path before2 = write("sql/users.sql", "SELECT 1;");
        Path after = write("sql/5_postfix.sql", "SELECT 2;");
        Path directory = temp.resolve("image");

        WorkingDirectory.write(directory, spec(Engine.MYSQL, BakeMode.DATA_DIR, "mysql:8.4.10", null, List.of(before1, before2), List.of(after)),
            new GeneratedScripts("-- schema", "-- data", null));

        assertThat(files(directory)).containsExactly(".database-test-image", ".gitignore", "Dockerfile", "bake.sh", "init.d/00-create-users.sql", "init.d/01-users.sql",
            "init.d/10-schema.sql", "init.d/20-data.sql", "init.d/90-postfix.sql", "mysql-client.cnf", "seed-entrypoint.sh");
        assertThat(Files.readString(directory.resolve(".gitignore"))).isEqualTo("/init.d/\n");
        assertThat(Files.readString(directory.resolve("init.d/01-users.sql"))).isEqualTo("SELECT 1;");
    }

    @Test
    void anInitScriptsImageOnPostgresHasNoSeedFiles() throws IOException
    {
        Path directory = temp.resolve("image");
        WorkingDirectory.write(directory, spec(Engine.POSTGRESQL, BakeMode.INIT_SCRIPTS, "postgres:18.7", null, List.of(), List.of()),
            new GeneratedScripts("-- schema", null, "-- triggers"));

        assertThat(files(directory)).containsExactly(".database-test-image", ".gitignore", "Dockerfile", "init.d/10-schema.sql", "init.d/30-triggers.sql");
    }

    @Test
    void anEarlierBuildIsReplaced() throws IOException
    {
        Path directory = temp.resolve("image");
        GeneratedScripts scripts = new GeneratedScripts("-- schema", "-- data", "-- triggers");
        WorkingDirectory.write(directory, spec(Engine.MYSQL, BakeMode.DATA_DIR, "mysql:8.4.10", null, List.of(), List.of()), scripts);
        Files.writeString(directory.resolve("init.d/stale.sql"), "x");
        Files.createSymbolicLink(directory.resolve("link"), temp);

        WorkingDirectory.write(directory, spec(Engine.MYSQL, BakeMode.INIT_SCRIPTS, "mysql:8.4.10", null, List.of(), List.of()), new GeneratedScripts("-- schema", null, null));

        assertThat(files(directory)).containsExactly(".database-test-image", ".gitignore", "Dockerfile", "init.d/10-schema.sql", "mysql-client.cnf");
        assertThat(temp).exists();
    }

    @Test
    void aClearThatStopsAfterAnyDeletionKeepsTheGitignoreNextToTheRowsAndTheNextBuildRecovers() throws IOException
    {
        ImageSpec spec = spec(Engine.MYSQL, BakeMode.DATA_DIR, "mysql:8.4.10", null, List.of(), List.of());
        GeneratedScripts scripts = new GeneratedScripts("-- schema", "-- data", null);
        // The order in which a file system lists the files is not specified; this one is the worst.
        List<String> listed = List.of(".gitignore", ".database-test-image", "Dockerfile", "bake.sh", "init.d", "mysql-client.cnf", "seed-entrypoint.sh");

        for (int deletions = 0; deletions <= listed.size(); deletions++) {
            Path directory = temp.resolve("image-" + deletions);
            WorkingDirectory.write(directory, spec, scripts);
            List<String> written = files(directory);
            List<Path> order = WorkingDirectory.deletionOrder(listed.stream().map(directory::resolve).toList());
            assertThat(order).hasSize(listed.size());
            for (Path child : order.subList(0, deletions)) {
                WorkingDirectory.deleteRecursively(child);
            }

            if (Files.exists(directory.resolve("init.d"))) {
                assertThat(directory.resolve(".gitignore")).as("the .gitignore next to init.d after %d deletions", deletions).exists();
            }
            WorkingDirectory.write(directory, spec, scripts);
            assertThat(files(directory)).isEqualTo(written);
        }
    }

    @Test
    void aBuildThatCannotDeleteTheRowsKeepsTheGitignoreAndTheNextBuildRecovers() throws IOException
    {
        ImageSpec spec = spec(Engine.MYSQL, BakeMode.DATA_DIR, "mysql:8.4.10", null, List.of(), List.of());
        GeneratedScripts scripts = new GeneratedScripts("-- schema", "-- data", null);
        Path directory = temp.resolve("image");
        WorkingDirectory.write(directory, spec, scripts);
        List<String> written = files(directory);
        Path init = directory.resolve("init.d");
        Files.setPosixFilePermissions(init, PosixFilePermissions.fromString("r-xr-xr-x"));
        assumeThat(Files.isWritable(init)).as("root deletes from a read-only directory too").isFalse();

        assertThatThrownBy(() -> WorkingDirectory.write(directory, spec, scripts)).isInstanceOf(ImageException.class).hasMessageStartingWith("Cannot write the working directory");
        assertThat(files(directory)).contains(".database-test-image", ".gitignore", "init.d/20-data.sql");

        Files.setPosixFilePermissions(init, PosixFilePermissions.fromString("rwxr-xr-x"));
        WorkingDirectory.write(directory, spec, scripts);
        assertThat(files(directory)).isEqualTo(written);
    }

    @Test
    void aDirectoryWithFilesButNoMarkerIsNeverDeleted() throws IOException
    {
        Path directory = Files.createDirectories(temp.resolve("src"));
        Files.writeString(directory.resolve("Main.java"), "class Main {}");
        Files.writeString(directory.resolve(".gitignore"), "x");

        assertThatThrownBy(() -> WorkingDirectory.write(directory, spec(Engine.MYSQL, BakeMode.DATA_DIR, "mysql:8.4.10", null, List.of(), List.of()),
            new GeneratedScripts("-- schema", null, null)))
            .isInstanceOf(ImageException.class)
            .hasMessage("The working directory " + directory + " holds files, but no .database-test-image file of an earlier build. Every build deletes the working"
                + " directory, so point it at an empty or new directory");
        assertThat(files(directory)).containsExactly(".gitignore", "Main.java");
    }

    @Test
    void aDirectoryWithOnlyAGitignoreIsTakenOver() throws IOException
    {
        Path directory = Files.createDirectories(temp.resolve("image"));
        Files.writeString(directory.resolve(".gitignore"), "x");

        WorkingDirectory.write(directory, spec(Engine.POSTGRESQL, BakeMode.INIT_SCRIPTS, "postgres:18.7", null, List.of(), List.of()), new GeneratedScripts("s", null, null));

        assertThat(Files.readString(directory.resolve(".gitignore"))).isEqualTo("/init.d/\n");
    }

    @Test
    void aFileInPlaceOfTheDirectoryFails() throws IOException
    {
        Path file = write("image", "x");
        assertThatThrownBy(() -> WorkingDirectory.write(file, spec(Engine.POSTGRESQL, BakeMode.INIT_SCRIPTS, "postgres:18.7", null, List.of(), List.of()),
            new GeneratedScripts("s", null, null)))
            .hasMessage("The working directory " + file + " exists and is no directory");
    }

    @Test
    void reportsEveryConfigurationProblemAndWritesNothing() throws IOException
    {
        Path directory = temp.resolve("image");
        Path inside = directory.resolve("before.sql");
        Path script = write("sql/setup.sh", "echo");
        ImageSpec spec = spec(Engine.MYSQL, BakeMode.DATA_DIR, null, directory.resolve("Dockerfile.base"), List.of(inside, script), List.of());

        assertThat(WorkingDirectory.configurationProblems(directory, spec)).containsExactly(
            "The before file " + script + " is no .sql file; the init scripts run without a network, so only SQL files are supported",
            "The input " + inside + " is inside the working directory " + directory + ", which every build deletes; move it out",
            "The input " + directory.resolve("Dockerfile.base") + " is inside the working directory " + directory + ", which every build deletes; move it out");
        assertThatThrownBy(() -> WorkingDirectory.write(directory, spec, new GeneratedScripts("s", null, null))).isInstanceOf(ImageException.class);
        assertThat(directory).doesNotExist();
    }

    @Test
    void aMissingInputFailsBeforeTheDirectoryIsCleared() throws IOException
    {
        Path directory = temp.resolve("image");
        WorkingDirectory.write(directory, spec(Engine.MYSQL, BakeMode.INIT_SCRIPTS, "mysql:8.4.10", null, List.of(), List.of()), new GeneratedScripts("s", null, null));

        Path missing = temp.resolve("sql/missing.sql");
        assertThatThrownBy(() -> WorkingDirectory.write(directory, spec(Engine.MYSQL, BakeMode.INIT_SCRIPTS, "mysql:8.4.10", null, List.of(missing), List.of()),
            new GeneratedScripts("s", null, null)))
            .hasMessage("The before file " + missing + " does not exist");
        assertThat(directory.resolve("init.d/10-schema.sql")).exists();
    }

    @Test
    void writtenFilesAreReadableByEveryUserWhateverTheModeOfTheirSource() throws IOException
    {
        Path before = write("sql/private.sql", "SELECT 1;");
        Files.setPosixFilePermissions(before, PosixFilePermissions.fromString("rw-------"));
        Path directory = temp.resolve("image");
        WorkingDirectory.write(directory, spec(Engine.MYSQL, BakeMode.DATA_DIR, "mysql:8.4.10", null, List.of(before), List.of()), new GeneratedScripts("s", null, null));

        assertThat(Files.getPosixFilePermissions(directory.resolve("init.d/00-private.sql"))).isEqualTo(PosixFilePermissions.fromString("rw-r--r--"));
        assertThat(Files.getPosixFilePermissions(directory.resolve("init.d"))).isEqualTo(PosixFilePermissions.fromString("rwxr-xr-x"));
        assertThat(Files.getPosixFilePermissions(directory)).isEqualTo(PosixFilePermissions.fromString("rwxr-xr-x"));
    }

    @Test
    void aGitignoreDirectoryIsNoGitignore() throws IOException
    {
        Path directory = Files.createDirectories(temp.resolve("image/.gitignore"));
        Files.writeString(directory.resolve("kept.txt"), "kept");

        assertThatThrownBy(() -> WorkingDirectory.write(directory.getParent(), spec(Engine.MYSQL, BakeMode.INIT_SCRIPTS, "mysql:8.4.10", null, List.of(), List.of()),
            new GeneratedScripts("s", null, null))).hasMessageContaining("holds files, but no .database-test-image file");
        assertThat(directory.resolve("kept.txt")).exists();
    }

    @Test
    void anInputReachedThroughALinkIsStillInsideTheWorkingDirectory() throws IOException
    {
        Path directory = Files.createDirectories(temp.resolve("image"));
        Path link = Files.createSymbolicLink(temp.resolve("link"), directory);
        Path inside = link.resolve("before.sql");

        assertThat(WorkingDirectory.configurationProblems(directory, spec(Engine.MYSQL, BakeMode.INIT_SCRIPTS, "mysql:8.4.10", null, List.of(inside), List.of())))
            .containsExactly("The input " + inside + " is inside the working directory " + directory + ", which every build deletes; move it out");
    }

    static ImageSpec spec(Engine engine, BakeMode bake, @Nullable String base, @Nullable Path dockerfile, List<Path> before, List<Path> after)
    {
        return new ImageSpec(engine, base, dockerfile, List.of("linux/amd64", "linux/arm64"), bake, new ImageCredentials("test", "test", "shop", null), before, after);
    }

    private Path write(String relative, String text) throws IOException
    {
        Path file = temp.resolve(relative);
        Files.createDirectories(file.getParent());
        return Files.writeString(file, text, StandardCharsets.UTF_8);
    }

    private static List<String> files(Path directory) throws IOException
    {
        try (Stream<Path> walk = Files.walk(directory)) {
            return walk.filter(path -> !Files.isDirectory(path)).map(path -> directory.relativize(path).toString()).sorted().toList();
        }
    }
}
