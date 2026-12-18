package org.framefork.database.test.image.internal.archive;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.framefork.database.test.image.internal.archive.ArchivePlan.Move;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ArchiveExecutorTest
{

    @TempDir
    Path dir;

    private Path migrations;

    private Path first;

    private Path second;

    private Path conf;

    private final List<String> log = new ArrayList<>();

    @BeforeEach
    void setUp() throws IOException
    {
        migrations = Files.createDirectory(dir.resolve("migration"));
        first = Files.writeString(migrations.resolve("V202401011200__a.sql"), "SELECT 1;\n");
        conf = Files.writeString(migrations.resolve("V202401011200__a.sql.conf"), "executeInTransaction=false\n");
        second = Files.writeString(migrations.resolve("V202402011200__b.sql"), "SELECT 2;\n");
    }

    @AfterEach
    void clearInterrupt()
    {
        Thread.interrupted();
    }

    @Test
    void movesTheFilesInPlanOrderAndCreatesTheTargetFolders() throws Exception
    {
        Path archive = dir.resolve("archive/2024");
        Path secondArchive = dir.resolve("archive-2");
        ArchivePlan plan = new ArchivePlan(List.of(
            new Move(first, archive.resolve("V202401011200__a.sql")),
            new Move(conf, archive.resolve("V202401011200__a.sql.conf")),
            new Move(second, archive.resolve("V202402011200__b.sql")),
            new Move(archive.resolve("V202401011200__a.sql"), secondArchive.resolve("V202401011200__a.sql"))));

        ArchiveExecutor.execute(plan, log::add);

        assertThat(secondArchive.resolve("V202401011200__a.sql")).hasContent("SELECT 1;");
        assertThat(archive.resolve("V202401011200__a.sql.conf")).hasContent("executeInTransaction=false");
        assertThat(archive.resolve("V202402011200__b.sql")).hasContent("SELECT 2;");
        assertThat(migrations).isEmptyDirectory();
        assertThat(log).containsExactly(
            "Moved " + first + " -> " + archive.resolve("V202401011200__a.sql"),
            "Moved " + conf + " -> " + archive.resolve("V202401011200__a.sql.conf"),
            "Moved " + second + " -> " + archive.resolve("V202402011200__b.sql"),
            "Moved " + archive.resolve("V202401011200__a.sql") + " -> " + secondArchive.resolve("V202401011200__a.sql"));
    }

    @Test
    void neverReplacesAFileAndPutsEverythingBack() throws IOException
    {
        Path archive = Files.createDirectory(dir.resolve("archive"));
        Path taken = Files.writeString(archive.resolve("V202402011200__b.sql"), "other\n");
        Path created = dir.resolve("archive-new");
        ArchivePlan plan = new ArchivePlan(List.of(
            new Move(first, created.resolve("V202401011200__a.sql")),
            new Move(second, taken)));

        assertThatThrownBy(() -> ArchiveExecutor.execute(plan, log::add))
            .isInstanceOfSatisfying(ArchiveException.class, e -> assertThat(e.problems()).containsExactly(
                "Cannot move " + second + " -> " + taken + ": a file of that name is there already",
                "Every file that was already moved is back in place."));

        assertOriginalState();
        assertThat(taken).hasContent("other");
        assertThat(created).doesNotExist();
        assertThat(log).isEmpty();
    }

    @Test
    void putsEverythingBackAfterAFailedMoveAndRemovesTheCreatedFolders() throws IOException
    {
        Path archive = dir.resolve("archive/deep/2024");
        AtomicInteger calls = new AtomicInteger();
        ArchivePlan plan = new ArchivePlan(List.of(
            new Move(first, archive.resolve("V202401011200__a.sql")),
            new Move(conf, archive.resolve("V202401011200__a.sql.conf")),
            new Move(second, archive.resolve("V202402011200__b.sql"))));

        assertThatThrownBy(() -> ArchiveExecutor.execute(plan, log::add, (from, to) -> {
            if (calls.incrementAndGet() == 3) {
                throw new IOException("No space left on device");
            }
            Files.move(from, to);
        }))
            .isInstanceOfSatisfying(ArchiveException.class, e -> assertThat(e.problems()).containsExactly(
                "Cannot move " + second + " -> " + archive.resolve("V202402011200__b.sql") + ": No space left on device",
                "Every file that was already moved is back in place."));

        assertOriginalState();
        assertThat(dir.resolve("archive")).doesNotExist();
        assertThat(log).isEmpty();
    }

    @Test
    void namesTheFilesThatCouldNotGoBack() throws IOException
    {
        Path archive = dir.resolve("archive");
        Path stuck = archive.resolve("V202401011200__a.sql");
        AtomicInteger calls = new AtomicInteger();
        ArchivePlan plan = new ArchivePlan(List.of(new Move(first, stuck), new Move(second, archive.resolve("V202402011200__b.sql"))));

        assertThatThrownBy(() -> ArchiveExecutor.execute(plan, log::add, (from, to) -> {
            int call = calls.incrementAndGet();
            if (call == 2) {
                throw new IOException("No space left on device");
            }
            if (call == 3) {
                throw new IOException("Read-only file system");
            }
            Files.move(from, to);
        }))
            .isInstanceOfSatisfying(ArchiveException.class, e -> assertThat(e.problems()).containsExactly(
                "Cannot move " + second + " -> " + archive.resolve("V202402011200__b.sql") + ": No space left on device",
                stuck + ": could not be moved back to " + first + " (Read-only file system); move it by hand"));

        assertThat(stuck).exists();
        assertThat(second).exists();
    }

    @Test
    void anInterruptionPutsEverythingBackAndIsRaisedAgain() throws IOException
    {
        Path archive = dir.resolve("archive");
        ArchivePlan plan = new ArchivePlan(List.of(
            new Move(first, archive.resolve("V202401011200__a.sql")),
            new Move(conf, archive.resolve("V202401011200__a.sql.conf")),
            new Move(second, archive.resolve("V202402011200__b.sql"))));

        assertThatThrownBy(() -> ArchiveExecutor.execute(plan, log::add, (from, to) -> {
            Files.move(from, to);
            if (from.equals(conf)) {
                Thread.currentThread().interrupt();
            }
        }))
            .isInstanceOf(InterruptedException.class)
            .hasMessage("Archiving was interrupted; every file that was already moved is back in place");

        assertOriginalState();
        assertThat(archive).doesNotExist();
        assertThat(log).isEmpty();
    }

    @Test
    void anInterruptionWhoseRollbackFailsKeepsTheThreadInterrupted() throws IOException
    {
        Path archive = dir.resolve("archive");
        Path stuck = archive.resolve("V202401011200__a.sql");
        AtomicInteger calls = new AtomicInteger();
        ArchivePlan plan = new ArchivePlan(List.of(new Move(first, stuck), new Move(second, archive.resolve("V202402011200__b.sql"))));

        assertThatThrownBy(() -> ArchiveExecutor.execute(plan, log::add, (from, to) -> {
            if (calls.incrementAndGet() == 2) {
                throw new IOException("Read-only file system");
            }
            Files.move(from, to);
            Thread.currentThread().interrupt();
        }))
            .isInstanceOfSatisfying(ArchiveException.class, e -> assertThat(e.problems()).containsExactly(
                "Archiving was interrupted.",
                stuck + ": could not be moved back to " + first + " (Read-only file system); move it by hand"));

        assertThat(Thread.currentThread().isInterrupted()).isTrue();
        assertThat(stuck).exists();
    }

    @Test
    void namesAFolderItCannotCreate() throws IOException
    {
        Path created = dir.resolve("archive");
        Path blocking = Files.writeString(dir.resolve("blocking"), "a file, not a folder\n");
        ArchivePlan plan = new ArchivePlan(List.of(
            new Move(first, created.resolve("V202401011200__a.sql")),
            new Move(second, blocking.resolve("2024/V202402011200__b.sql"))));

        assertThatThrownBy(() -> ArchiveExecutor.execute(plan, log::add))
            .isInstanceOfSatisfying(ArchiveException.class, e -> assertThat(e.problems()).containsExactly(
                "Cannot create the folder " + blocking + ": a file of that name is there already",
                "Every file that was already moved is back in place."));

        assertOriginalState();
        assertThat(created).doesNotExist();
        assertThat(blocking).isRegularFile();
    }

    @Test
    void anEmptyPlanDoesNothing() throws Exception
    {
        ArchiveExecutor.execute(new ArchivePlan(List.of()), log::add);

        assertOriginalState();
        assertThat(log).isEmpty();
    }

    private void assertOriginalState()
    {
        assertThat(first).hasContent("SELECT 1;");
        assertThat(conf).hasContent("executeInTransaction=false");
        assertThat(second).hasContent("SELECT 2;");
    }
}
