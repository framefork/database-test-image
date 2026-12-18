package org.framefork.database.test.image.internal.archive;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.framefork.database.test.image.internal.archive.ArchivePlan.Move;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ArchivePlannerTest
{

    private static final Instant NOW = Instant.parse("2026-12-18T12:00:00Z");

    private static final OlderThan THREE_MONTHS = OlderThan.parse("3 months");

    @TempDir
    Path dir;

    private Path migrations;

    private Path archive;

    private final List<String> log = new ArrayList<>();

    private final List<HistoryRow> production = new ArrayList<>();

    private final List<HistoryRow> tenant = new ArrayList<>();

    @BeforeEach
    void setUp() throws IOException
    {
        migrations = Files.createDirectory(dir.resolve("migration"));
        archive = dir.resolve("archive");
    }

    @Test
    void movesOldMigrationsThatProductionAppliedAndKeepsTheNewestOne() throws IOException
    {
        Path old = migration("V202601011200__create_orders.sql", "CREATE TABLE orders (id int);\n");
        Path older = migration("V202501011200__create_users.sql", "CREATE TABLE users (id int);\n");
        Path recent = migration("V202612011200__add_index.sql", "CREATE INDEX i ON orders (id);\n");
        applied(production, older, old, recent);

        ArchivePlan plan = plan(rule(migrations, archive, "production"));

        assertThat(plan.moves()).containsExactly(new Move(older, archive.resolve(older.getFileName())), new Move(old, archive.resolve(old.getFileName())));
        assertThat(log).containsExactly("Archive " + migrations + " -> " + archive + " (older than 3 months): 2 to move, 1 kept");
    }

    @Test
    void theNewestMigrationStaysEvenWhenItIsOldEnough() throws IOException
    {
        Path first = migration("V202501011200__a.sql", "SELECT 1;\n");
        Path newest = migration("V202502011200__b.sql", "SELECT 2;\n");
        applied(production, first, newest);

        ArchivePlan plan = plan(rule(migrations, archive, "production"));

        assertThat(plan.moves()).containsExactly(new Move(first, archive.resolve(first.getFileName())));
        assertThat(log).containsExactly(
            "Keeping " + newest + ": the newest migration of a folder stays, so that Flyway reports the archived ones as missing",
            "Archive " + migrations + " -> " + archive + " (older than 3 months): 1 to move, 1 kept");
    }

    @Test
    void aMigrationMovesOnlyWhenItsTimeIsStrictlyBeforeTheCutoffInUtc() throws IOException
    {
        Path before = migration("V20260918115959__before.sql", "SELECT 1;\n");
        Path atCutoff = migration("V20260918120000__at.sql", "SELECT 2;\n");
        Path newest = migration("V20261218110000__newest.sql", "SELECT 3;\n");
        applied(production, before, atCutoff, newest);

        ArchivePlan plan = plan(rule(migrations, archive, "production"));

        assertThat(plan.moves()).extracting(Move::from).containsExactly(before);
    }

    @Test
    void monthsFollowTheCalendarAndClampTheDay()
    {
        LocalDateTime endOfMarch = LocalDateTime.of(2026, 3, 31, 10, 0);

        assertThat(OlderThan.parse("1 month").before(endOfMarch)).isEqualTo(LocalDateTime.of(2026, 2, 28, 10, 0));
        assertThat(OlderThan.parse("1 month").before(LocalDateTime.of(2028, 3, 31, 10, 0))).isEqualTo(LocalDateTime.of(2028, 2, 29, 10, 0));
        assertThat(OlderThan.parse("1 year").before(LocalDateTime.of(2028, 2, 29, 10, 0))).isEqualTo(LocalDateTime.of(2027, 2, 28, 10, 0));
        assertThat(OlderThan.parse(" 2 weeks ").before(endOfMarch)).isEqualTo(LocalDateTime.of(2026, 3, 17, 10, 0));
        assertThat(OlderThan.parse("90 DAYS").before(endOfMarch)).isEqualTo(LocalDateTime.of(2025, 12, 31, 10, 0));
        assertThat(OlderThan.parse("1 day")).hasToString("1 day");
        assertThat(OlderThan.parse("3 month")).hasToString("3 months");
    }

    @Test
    void refusesAnAgeThatIsNotANumberAndAUnit()
    {
        for (String age : List.of("3", "months", "3 moons", "-1 day", "1.5 years", "0 days", "3months")) {
            assertThatThrownBy(() -> OlderThan.parse(age)).as(age).isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Test
    void readsTheTimeFromTwelveOrFourteenDigitsOfTheVersion()
    {
        assertThat(ArchivePlanner.timestamp(version("2026.01.31.1200"))).isEqualTo(LocalDateTime.of(2026, 1, 31, 12, 0));
        assertThat(ArchivePlanner.timestamp(version("202601311200.5"))).isEqualTo(LocalDateTime.of(2026, 1, 31, 12, 0));
        assertThat(ArchivePlanner.timestamp(version("20260131120059"))).isEqualTo(LocalDateTime.of(2026, 1, 31, 12, 0, 59));
        assertThat(ArchivePlanner.timestamp(version("2026013112005"))).isEqualTo(LocalDateTime.of(2026, 1, 31, 12, 0));
        assertThat(ArchivePlanner.timestamp(version("20260131"))).isNull();
        assertThat(ArchivePlanner.timestamp(version("202601312500"))).isNull();
        assertThat(ArchivePlanner.timestamp(version("202602301200"))).isNull();
        assertThat(ArchivePlanner.timestamp(version("20260131120075"))).isNull();
        assertThat(ArchivePlanner.timestamp(version("7"))).isNull();
    }

    @Test
    void readsMigrationNamesAsFlywayDoes()
    {
        assertThat(ArchivePlanner.versionOf("V202601311200__create_orders.sql")).isEqualTo(version("202601311200"));
        assertThat(ArchivePlanner.versionOf("V2026_01_31_1200__a__b.sql")).isEqualTo(version("2026.01.31.1200"));
        assertThat(ArchivePlanner.versionOf("V8.sql")).isEqualTo(version("8"));
        assertThat(ArchivePlanner.versionOf("V8__x.SQL")).isEqualTo(version("8"));
        assertThat(ArchivePlanner.versionOf("v8__x.sql")).isNull();
        assertThat(ArchivePlanner.versionOf("R__view.sql")).isNull();
        assertThat(ArchivePlanner.versionOf("U8__undo.sql")).isNull();
        assertThat(ArchivePlanner.versionOf("V8__x.sql.conf")).isNull();
        assertThat(ArchivePlanner.versionOf("V8__x.txt")).isNull();
        assertThat(ArchivePlanner.versionOf("V__x.sql")).isNull();
        assertThat(ArchivePlanner.versionOf("VIEWS.sql")).isNull();
    }

    @Test
    void otherFilesNeverMove() throws IOException
    {
        Path repeatable = migration("R__views.sql", "SELECT 1;\n");
        Path readme = migration("README.md", "notes\n");
        Path unknown = migration("Vx__not_a_version.sql", "SELECT 2;\n");
        Files.createDirectory(migrations.resolve("V202401011200__folder.sql"));
        Path old = migration("V202401011200__a.sql", "SELECT 3;\n");
        Path newest = migration("V202612011200__b.sql", "SELECT 4;\n");
        applied(production, old, newest);

        ArchivePlan plan = plan(rule(migrations, archive, "production"));

        assertThat(plan.moves()).extracting(Move::from).containsExactly(old);
        assertThat(List.of(repeatable, readme, unknown)).allMatch(Files::exists);
    }

    @Test
    void aConfigurationFileMovesWithItsMigration() throws IOException
    {
        Path old = migration("V202401011200__a.sql", "SELECT 1;\n");
        Path conf = migration("V202401011200__a.sql.conf", "executeInTransaction=false\n");
        Path newest = migration("V202612011200__b.sql", "SELECT 2;\n");
        migration("V202612011200__b.sql.conf", "executeInTransaction=false\n");
        applied(production, old, newest);

        ArchivePlan plan = plan(rule(migrations, archive, "production"));

        assertThat(plan.moves()).containsExactly(new Move(old, archive.resolve(old.getFileName())), new Move(conf, archive.resolve(conf.getFileName())));
    }

    @Test
    void theLatestHistoryRowOfAVersionDecides() throws IOException
    {
        Path deleted = migration("V202401011200__deleted.sql", "SELECT 1;\n");
        Path undone = migration("V202401021200__undone.sql", "SELECT 2;\n");
        Path failed = migration("V202401031200__failed.sql", "SELECT 3;\n");
        Path reapplied = migration("V202401041200__reapplied.sql", "SELECT 4;\n");
        Path baseline = migration("V202401051200__baseline.sql", "SELECT 5;\n");
        Path missing = migration("V202401061200__missing.sql", "SELECT 6;\n");
        Path newest = migration("V202612011200__newest.sql", "SELECT 7;\n");
        production.add(new HistoryRow(1, "202401011200", "SQL", checksum(deleted), true));
        production.add(new HistoryRow(2, "202401021200", "SQL", checksum(undone), true));
        production.add(new HistoryRow(3, "202401031200", "SQL", checksum(failed), false));
        production.add(new HistoryRow(4, "202401041200", "DELETE", checksum(reapplied), true));
        production.add(new HistoryRow(5, "202401051200", "BASELINE", null, true));
        production.add(new HistoryRow(6, "202401011200", "DELETE", checksum(deleted), true));
        production.add(new HistoryRow(7, "202401021200", "UNDO_SQL", 12345, true));
        production.add(new HistoryRow(8, "202401041200.0", "SQL", checksum(reapplied), true));
        production.add(new HistoryRow(9, null, "SQL", 1, true));

        ArchivePlan plan = plan(rule(migrations, archive, "production"));

        assertThat(plan.moves()).extracting(Move::from).containsExactly(reapplied);
        assertThat(log).containsExactly(
            "Keeping " + deleted + ": not applied successfully on production",
            "Keeping " + undone + ": not applied successfully on production",
            "Keeping " + failed + ": not applied successfully on production",
            "Keeping " + baseline + ": not applied successfully on production",
            "Keeping " + missing + ": not applied successfully on production",
            "Archive " + migrations + " -> " + archive + " (older than 3 months): 1 to move, 6 kept");
        assertThat(newest).exists();
    }

    @Test
    void everyHistoryOfTheRuleMustHaveAppliedTheMigration() throws IOException
    {
        Path both = migration("V202401011200__both.sql", "SELECT 1;\n");
        Path onlyProduction = migration("V202401021200__only_production.sql", "SELECT 2;\n");
        Path newest = migration("V202612011200__newest.sql", "SELECT 3;\n");
        applied(production, both, onlyProduction, newest);
        applied(tenant, both, newest);

        ArchivePlan plan = plan(rule(migrations, archive, "production", "tenant"));

        assertThat(plan.moves()).extracting(Move::from).containsExactly(both);
        assertThat(log).contains("Keeping " + onlyProduction + ": not applied successfully on tenant");
    }

    @Test
    void aMigrationEditedAfterItWasAppliedFailsThePlan() throws IOException
    {
        Path edited = migration("V202401011200__edited.sql", "SELECT 1;\n");
        Path fine = migration("V202401021200__fine.sql", "SELECT 2;\n");
        Path newest = migration("V202612011200__newest.sql", "SELECT 3;\n");
        production.add(new HistoryRow(1, "202401011200", "SQL", 42, true));
        applied(production, fine, newest);
        int checksum = checksum(edited);

        assertThatThrownBy(() -> plan(rule(migrations, archive, "production", "tenant")))
            .isInstanceOfSatisfying(ArchiveException.class, e -> assertThat(e.problems()).containsExactly(
                edited + ": its checksum " + checksum + " differs from 42 in production, so the file changed after it was applied there; restore the applied content"
                    + " before archiving"));
    }

    @Test
    void refusesAMigrationThatIsNotUtf8() throws IOException
    {
        Path latin1 = migrations.resolve("V202401011200__latin1.sql");
        Files.write(latin1, "SELECT 'café';\n".getBytes(StandardCharsets.ISO_8859_1));
        Path newest = migration("V202612011200__newest.sql", "SELECT 3;\n");
        production.add(new HistoryRow(1, "202401011200", "SQL", 42, true));
        applied(production, newest);

        assertThatThrownBy(() -> plan(rule(migrations, archive, "production")))
            .isInstanceOfSatisfying(ArchiveException.class, e -> assertThat(e.problems()).containsExactly(latin1 + ": is not UTF-8 text, the only encoding archiving supports"));
    }

    @Test
    void refusesVersionsWithoutATime() throws IOException
    {
        Path plain = migration("V7__plain.sql", "SELECT 1;\n");
        Path badHour = migration("V202401012500__bad_hour.sql", "SELECT 2;\n");
        migration("V202612011200__newest.sql", "SELECT 3;\n");

        assertThatThrownBy(() -> plan(rule(migrations, archive, "production")))
            .isInstanceOfSatisfying(ArchiveException.class, e -> assertThat(e.problems()).containsExactlyInAnyOrder(
                plain + ": archiving needs versions that start with a time, yyyyMMddHHmm or yyyyMMddHHmmss in UTC",
                badHour + ": archiving needs versions that start with a time, yyyyMMddHHmm or yyyyMMddHHmmss in UTC"));
    }

    @Test
    void refusesTwoMigrationsOfOneVersion() throws IOException
    {
        Path same = migration("V202401011200__a.sql", "SELECT 1;\n");
        migration("V202401011200.0__b.sql", "SELECT 2;\n");

        assertThatThrownBy(() -> plan(rule(migrations, archive, "production")))
            .isInstanceOfSatisfying(ArchiveException.class, e -> assertThat(e.problems()).containsExactly(
                same + ": has the same version as V202401011200.0__b.sql, which Flyway refuses"));
    }

    @Test
    void chainedRulesSeeTheMovesOfEarlierOnes() throws IOException
    {
        Path oldest = migration("V202301011200__oldest.sql", "SELECT 1;\n");
        Path old = migration("V202302011200__old.sql", "SELECT 2;\n");
        Path newest = migration("V202612011200__newest.sql", "SELECT 3;\n");
        applied(production, oldest, old, newest);
        Path secondArchive = dir.resolve("archive-2");

        ArchivePlan plan = plan(rule(migrations, archive, "production"), new ArchiveRule(archive, secondArchive, OlderThan.parse("1 year"), List.of("production")));

        assertThat(plan.moves()).containsExactly(
            new Move(oldest, archive.resolve(oldest.getFileName())),
            new Move(old, archive.resolve(old.getFileName())),
            new Move(archive.resolve(oldest.getFileName()), secondArchive.resolve(oldest.getFileName())));
        assertThat(log).containsExactly(
            "Archive " + migrations + " -> " + archive + " (older than 3 months): 2 to move, 1 kept",
            "Keeping " + archive.resolve(old.getFileName()) + ": the newest migration of a folder stays, so that Flyway reports the archived ones as missing",
            "Archive " + archive + " -> " + secondArchive + " (older than 1 year): 1 to move, 1 kept");
    }

    @Test
    void refusesMissingFoldersAndNameClashes() throws IOException
    {
        Path old = migration("V202401011200__a.sql", "SELECT 1;\n");
        Path newest = migration("V202612011200__b.sql", "SELECT 2;\n");
        applied(production, old, newest);
        Files.createDirectory(archive);
        Files.writeString(archive.resolve(old.getFileName()), "other\n");
        Path nowhere = dir.resolve("missing/deeper");

        assertThatThrownBy(() -> plan(
            rule(migrations, archive, "production"),
            rule(dir.resolve("missing"), archive, "production"),
            rule(migrations, nowhere, "production"),
            rule(migrations, old, "production"),
            rule(migrations, migrations, "production")))
            .isInstanceOfSatisfying(ArchiveException.class, e -> assertThat(e.problems()).containsExactly(
                old + ": cannot move to " + archive.resolve(old.getFileName()) + ", a file of that name is there already",
                "The archive source " + dir.resolve("missing") + " is not a folder",
                "The parent folder of the archive target " + nowhere + " does not exist; create it, or point the target into an existing folder",
                "The archive target " + old + " exists and is not a folder",
                "The archive source " + migrations + " and target " + migrations + " are the same folder"));
    }

    @Test
    void aFolderNamedThroughALinkIsTheSameFolder() throws IOException
    {
        Path old = migration("V202401011200__a.sql", "SELECT 1;\n");
        Path older = migration("V202301011200__b.sql", "SELECT 2;\n");
        Path newest = migration("V202612011200__c.sql", "SELECT 3;\n");
        applied(production, older, old, newest);
        Path link = Files.createSymbolicLink(dir.resolve("migration-link"), migrations);
        Path linkedArchive = Files.createSymbolicLink(dir.resolve("archive-link"), dir.resolve("archive"));

        Path third = dir.resolve("archive-3");

        ArchivePlan plan = plan(rule(link, archive, "production"), rule(migrations, dir.resolve("archive-2"), "production"), rule(linkedArchive, third, "production"));

        assertThat(plan.moves()).containsExactly(
            new Move(link.resolve(older.getFileName()), archive.resolve(older.getFileName())),
            new Move(link.resolve(old.getFileName()), archive.resolve(old.getFileName())),
            new Move(linkedArchive.resolve(older.getFileName()), third.resolve(older.getFileName())));
        assertThat(log).containsExactly(
            "Archive " + link + " -> " + archive + " (older than 3 months): 2 to move, 1 kept",
            "Archive " + migrations + " -> " + dir.resolve("archive-2") + " (older than 3 months): 0 to move, 1 kept",
            "Keeping " + linkedArchive.resolve(old.getFileName()) + ": the newest migration of a folder stays, so that Flyway reports the archived ones as missing",
            "Archive " + linkedArchive + " -> " + third + " (older than 3 months): 1 to move, 1 kept");
    }

    @Test
    void refusesASourceAndTargetThatAreOneFolderThroughALink() throws IOException
    {
        Path link = Files.createSymbolicLink(dir.resolve("migration-link"), migrations);

        assertThatThrownBy(() -> plan(rule(migrations, link, "production"), rule(dir.resolve("migration-link/../migration"), migrations, "production")))
            .isInstanceOfSatisfying(ArchiveException.class, e -> assertThat(e.problems()).containsExactly(
                "The archive source " + migrations + " and target " + link + " are the same folder",
                "The archive source " + dir.resolve("migration-link/../migration") + " and target " + migrations + " are the same folder"));
    }

    @Test
    void refusesATargetThatIsADanglingLink() throws IOException
    {
        oldAndNewestApplied();
        Path link = Files.createSymbolicLink(dir.resolve("tlink"), dir.resolve("newdir"));

        assertThatThrownBy(() -> plan(rule(migrations, link, "production")))
            .isInstanceOfSatisfying(ArchiveException.class, e -> assertThat(e.problems()).containsExactly(
                "The archive target " + link + " is a symbolic link to a folder that does not exist, and no earlier rule creates it"));
    }

    @Test
    void refusesATargetThatIsALoopOfLinks() throws IOException
    {
        oldAndNewestApplied();
        Path x = Files.createSymbolicLink(dir.resolve("x"), dir.resolve("y"));
        Files.createSymbolicLink(dir.resolve("y"), dir.resolve("x"));

        assertThatThrownBy(() -> plan(rule(migrations, x, "production")))
            .isInstanceOfSatisfying(ArchiveException.class, e -> assertThat(e.problems()).containsExactly("The archive target " + x + " is a loop of symbolic links"));
    }

    @Test
    void refusesATargetBehindTheParentOfAMissingFolder() throws IOException
    {
        oldAndNewestApplied();
        Path target = dir.resolve("missing/../new");

        assertThatThrownBy(() -> plan(rule(migrations, target, "production")))
            .isInstanceOfSatisfying(ArchiveException.class, e -> assertThat(e.problems()).containsExactly(
                "The parent folder of the archive target " + target + " does not exist; create it, or point the target into an existing folder"));
    }

    @Test
    void aTargetThatIsALinkToAFolderAnEarlierRuleCreatesWorks() throws IOException
    {
        Path old = oldAndNewestApplied();
        Path link = Files.createSymbolicLink(dir.resolve("tlink"), archive);
        Files.createDirectory(dir.resolve("existing"));
        Path throughParent = dir.resolve("existing/../archive");

        ArchivePlan plan = plan(rule(migrations, archive, "production"), rule(migrations, link, "production"), rule(migrations, throughParent, "production"));

        assertThat(plan.moves()).containsExactly(new Move(old, archive.resolve(old.getFileName())));
        assertThat(log).containsExactly(
            "Archive " + migrations + " -> " + archive + " (older than 3 months): 1 to move, 1 kept",
            "Archive " + migrations + " -> " + link + " (older than 3 months): 0 to move, 1 kept",
            "Archive " + migrations + " -> " + throughParent + " (older than 3 months): 0 to move, 1 kept");
    }

    /** Writes an old, applied migration and a newer one, and returns the old one. */
    private Path oldAndNewestApplied() throws IOException
    {
        Path old = migration("V202401011200__a.sql", "SELECT 1;\n");
        Path newest = migration("V202612011200__b.sql", "SELECT 2;\n");
        applied(production, old, newest);
        return old;
    }

    @Test
    void aMigrationThatIsASymbolicLinkStays() throws IOException
    {
        Path real = Files.writeString(dir.resolve("shared.sql"), "SELECT 1;\n");
        Path link = Files.createSymbolicLink(migrations.resolve("V202401011200__linked.sql"), real);
        Path old = migration("V202402011200__a.sql", "SELECT 2;\n");
        Path newest = migration("V202612011200__b.sql", "SELECT 3;\n");
        applied(production, link, old, newest);

        ArchivePlan plan = plan(rule(migrations, archive, "production"));

        assertThat(plan.moves()).extracting(Move::from).containsExactly(old);
        assertThat(log).contains("Keeping " + link + ": a symbolic link, which archiving does not move");
    }

    @Test
    void aSuccessfulRowWithoutAChecksumFailsThePlan() throws IOException
    {
        Path old = migration("V202401011200__a.sql", "SELECT 1;\n");
        Path newest = migration("V202612011200__b.sql", "SELECT 2;\n");
        production.add(new HistoryRow(1, "202401011200", "SQL", null, true));
        applied(production, newest);

        assertThatThrownBy(() -> plan(rule(migrations, archive, "production")))
            .isInstanceOfSatisfying(ArchiveException.class, e -> assertThat(e.problems()).containsExactly(
                old + ": the row of version 202401011200 in production is a successful SQL migration without a checksum, so archiving cannot tell whether the file is"
                    + " the applied one"));
    }

    @Test
    void planningMovesNothing() throws IOException
    {
        Path old = migration("V202401011200__a.sql", "SELECT 1;\n");
        Path newest = migration("V202612011200__b.sql", "SELECT 2;\n");
        applied(production, old, newest);

        assertThat(plan(rule(migrations, archive, "production")).moves()).hasSize(1);

        assertThat(old).exists();
        assertThat(archive).doesNotExist();
    }

    @Test
    void refusesARuleWhoseHistoryWasNotGiven()
    {
        assertThatThrownBy(() -> ArchivePlanner.plan(List.of(rule(migrations, archive, "unknown")), Map.of(), NOW, log::add))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessage("No rows were given for the history unknown");
    }

    private ArchivePlan plan(ArchiveRule... rules)
    {
        return ArchivePlanner.plan(List.of(rules), Map.of("production", production, "tenant", tenant), NOW, log::add);
    }

    private static ArchiveRule rule(Path source, Path target, String... histories)
    {
        return new ArchiveRule(source, target, THREE_MONTHS, List.of(histories));
    }

    private Path migration(String name, String content) throws IOException
    {
        return Files.writeString(migrations.resolve(name), content);
    }

    /** Adds a successful SQL row with the file's checksum for each migration. */
    private static void applied(List<HistoryRow> history, Path... files) throws IOException
    {
        for (Path file : files) {
            String name = file.getFileName().toString();
            String version = name.substring(1, name.indexOf("__"));
            history.add(new HistoryRow(history.size() + 1, version, "SQL", checksum(file), true));
        }
    }

    private static int checksum(Path file) throws IOException
    {
        return FlywayChecksum.of(Files.readAllBytes(file));
    }

    private static MigrationVersion version(String text)
    {
        return Objects.requireNonNull(MigrationVersion.parse(text));
    }
}
