package org.framefork.database.test.image;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.framefork.database.test.image.internal.flow.ConfigurationCheck;
import org.framefork.database.test.image.internal.flow.TestImageFlow;
import org.framefork.database.test.image.internal.image.GeneratedScripts;
import org.framefork.database.test.image.internal.image.WorkingDirectory;
import org.framefork.database.test.image.manifest.DatabaseTestImageManifest;
import org.framefork.database.test.image.manifest.Engine;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The offline checks of {@link DatabaseTestImages#validate}, and the order of a build's first stages. The connections point at a port where nothing
 * listens, and no {@code docker} program exists, so a test that passes proves that nothing tried to connect or to run Docker.
 */
class DatabaseTestImagesValidateTest
{

    private static final String UNREACHABLE = "jdbc:mysql://127.0.0.1:1/shop";

    @TempDir
    Path temp;

    private final List<String> warnings = new ArrayList<>();

    private final List<String> infos = new ArrayList<>();

    private final TestImageLog log = new TestImageLog()
    {
        @Override
        public void info(String message)
        {
            infos.add(message);
        }

        @Override
        public void warn(String message)
        {
            warnings.add(message);
        }

        @Override
        public void output(String line)
        {
        }
    };

    private Path reference;

    private Path migrations;

    private Path archive;

    private Path before;

    @BeforeEach
    void files() throws IOException
    {
        reference = Files.writeString(temp.resolve("IntegrationTestBase.java"), "class IntegrationTestBase { static final String MYSQL_IMAGE_TAG = \"old\"; }\n");
        migrations = Files.createDirectories(temp.resolve("db/migration"));
        Files.writeString(migrations.resolve("V202401010000__first.sql"), "CREATE TABLE a (id int);\n");
        Files.writeString(migrations.resolve("V202402010000__second.sql"), "CREATE TABLE b (id int);\n");
        archive = temp.resolve("db/archive");
        before = Files.writeString(temp.resolve("before.sql"), "CREATE USER reader;\n");
    }

    @Test
    void aValidImageWithoutAnEarlierBuildAsksForTheBuild()
    {
        assertThat(DatabaseTestImages.validate(configuration(image()), "shop", log))
            .containsExactly(noEarlierBuild());
        assertThat(warnings).isEmpty();
    }

    @Test
    void theProblemOfAMissingBuildNamesTheCallersBuildCommand()
    {
        assertThat(DatabaseTestImages.validate(configuration(image()), "shop", log, "buildShopTestImage"))
            .containsExactly("The working directory " + temp.resolve("image") + " holds no build yet. Run buildShopTestImage once and commit the directory, except"
                + " init.d/; until then, this check fails");
    }

    /** Writes the working directory and the manifest, as a build that ended with the tag does. */
    private void writeBuild(TestImagesConfiguration configuration, GeneratedScripts scripts, String tag)
    {
        ConfigurationCheck.CheckedImage checked = Objects.requireNonNull(ConfigurationCheck.check(configuration, "shop", null).image());
        WorkingDirectory.write(checked.workingDirectory(), checked.spec(), scripts);
        TestImageFlow.manifest(configuration, checked).write(checked.workingDirectory(), tag);
        assertThat(DatabaseTestImageManifest.load(checked.workingDirectory()).image().tag()).isEqualTo(tag);
    }

    private String noEarlierBuild()
    {
        return "The working directory " + temp.resolve("image") + " holds no build yet. Run DatabaseTestImages.build for the image shop once and commit the"
            + " directory, except init.d/; until then, this check fails";
    }

    @Test
    void validateComparesTheCommittedPartOfTheWorkingDirectory() throws IOException
    {
        TestImagesConfiguration configuration = configuration(image());
        Path directory = temp.resolve("image");
        writeBuild(configuration, new GeneratedScripts("CREATE TABLE shop.orders (id int);\n", null, null), "old");
        assertThat(DatabaseTestImages.validate(configuration, "shop", log)).isEmpty();
        assertThat(infos).containsExactly("Test image shop: configuration and working directory are up to date (tag old)");

        Files.writeString(directory.resolve("Dockerfile"), "\n", java.nio.file.StandardOpenOption.APPEND);
        Files.delete(directory.resolve("bake.sh"));
        Files.writeString(directory.resolve("notes.txt"), "mine\n");
        Files.writeString(directory.resolve("init.d/99-extra.sql"), "SELECT 1;\n");
        assertThat(DatabaseTestImages.validate(configuration, "shop", log)).containsExactly(
            directory.resolve("Dockerfile") + " differs from what the configuration generates; run the build",
            directory.resolve("bake.sh") + " is missing; run the build",
            directory.resolve("notes.txt") + " is not generated by the configuration; run the build");
        assertThat(infos).hasSize(1);
    }

    @Test
    void referencesThatDisagreeWithTheManifestAreAProblem() throws IOException
    {
        Path otherReference = Files.writeString(temp.resolve("compose.yaml"), "image: shop:newer\n");
        TestImagesConfiguration.Image base = image();
        TestImagesConfiguration.Image image = new TestImagesConfiguration.Image(base.name(), base.databases(), base.before(), base.after(), base.container(), base.bake(),
            base.definers(), base.credentials(), base.workingDirectory(), List.of(base.references().getFirst(),
                new TestImagesConfiguration.RegexReference(otherReference.toFile(), "^image: shop:(\\S+)$")), base.archiveRules());
        TestImagesConfiguration configuration = configuration(image);
        writeBuild(configuration, new GeneratedScripts("SELECT 1;\n", null, null), "old");

        assertThat(DatabaseTestImages.validate(configuration, "shop", log)).containsExactly(temp.resolve("image/database-test-image.json")
            + " names the tag old, but the references hold newer; run the build");
        assertThat(infos).isEmpty();
    }

    @Test
    void aMissingOrStaleManifestIsAProblem() throws IOException
    {
        Path manifest = temp.resolve("image/database-test-image.json");
        writeBuild(configuration(image()), new GeneratedScripts("SELECT 1;\n", null, null), "old");
        Files.delete(manifest);
        assertThat(DatabaseTestImages.validate(configuration(image()), "shop", log, "buildShopTestImage"))
            .containsExactly(manifest + " is missing. Run buildShopTestImage and commit the manifest with the working directory; until then, this check fails");

        writeBuild(configuration(image()), new GeneratedScripts("SELECT 1;\n", null, null), "old");
        TestImagesConfiguration.Image base = image();
        TestImagesConfiguration.Database database = base.databases().getFirst();
        TestImagesConfiguration.Database withoutCurrencies = new TestImagesConfiguration.Database(database.name(), database.connection(), database.schemaName(),
            database.include(), database.exclude(), database.kinds(), database.data().stream().filter(TestImagesConfiguration.DataTable::migrationHistory).toList());
        assertThat(DatabaseTestImages.validate(configuration(withDatabases(base, withoutCurrencies)), "shop", log))
            .containsExactly(manifest + " differs from what the configuration generates; run the build");

        Files.writeString(manifest, "{\"image\": [}");
        assertThat(DatabaseTestImages.validate(configuration(image()), "shop", log))
            .containsExactly(manifest + " differs from what the configuration generates; run the build");
    }

    @Test
    void changedCredentialsMakeTheManifestStale()
    {
        writeBuild(configuration(image()), new GeneratedScripts("SELECT 1;\n", null, null), "old");

        assertThat(DatabaseTestImages.validate(configuration(withCredentials(image(), new TestImagesConfiguration.Credentials("test", "test", "shop", "root"))), "shop", log))
            .containsExactly(settingsChanged(), temp.resolve("image/database-test-image.json") + " differs from what the configuration generates; run the build");
    }

    @Test
    void theManifestHoldsTheMySqlRootPasswordOnlyWhenTheConfigurationSetsIt()
    {
        TestImagesConfiguration configuration = configuration(withCredentials(image(), new TestImagesConfiguration.Credentials("app", "app-secret", "shop", "root-secret")));
        ConfigurationCheck.CheckedImage checked = Objects.requireNonNull(ConfigurationCheck.check(configuration, "shop", null).image());

        String json = TestImageFlow.manifest(configuration, checked).json("old");

        assertThat(json).contains("""
              "credentials": {
                "user": "app",
                "password": "app-secret",
                "database": "shop",
                "rootPassword": "root-secret"
              },
            """);
        assertThat(DatabaseTestImageManifest.parse(json).credentials())
            .isEqualTo(new org.framefork.database.test.image.manifest.Credentials("app", "app-secret", "shop", "root-secret"));
    }

    @Test
    void theReaderReadsTheCredentialsAsTheWriterEscapedThem()
    {
        TestImagesConfiguration.Credentials credentials = new TestImagesConfiguration.Credentials("u\"s\\e'r<>&=", "Příliš žluťoučký kůň \uD83D\uDC0E 名前",
            "a/b\u2028c\u2029d", "root\\\"secret");
        TestImagesConfiguration configuration = configuration(withCredentials(image(), credentials));
        ConfigurationCheck.CheckedImage checked = Objects.requireNonNull(ConfigurationCheck.check(configuration, "shop", null).image());

        assertThat(DatabaseTestImageManifest.parse(TestImageFlow.manifest(configuration, checked).json("old")).credentials()).isEqualTo(
            new org.framefork.database.test.image.manifest.Credentials(credentials.user(), credentials.password(), credentials.database(), credentials.rootPassword()));
    }

    private static TestImagesConfiguration.Image withCredentials(TestImagesConfiguration.Image image, TestImagesConfiguration.Credentials credentials)
    {
        return new TestImagesConfiguration.Image(image.name(), image.databases(), image.before(), image.after(), image.container(), image.bake(), image.definers(),
            credentials, image.workingDirectory(), image.references(), image.archiveRules());
    }

    @Test
    void aManifestWithAnotherTagThanTheReferencesIsAProblem() throws IOException
    {
        writeBuild(configuration(image()), new GeneratedScripts("SELECT 1;\n", null, null), "202612181000-3f9a0c41b2de");

        assertThat(DatabaseTestImages.validate(configuration(image()), "shop", log)).containsExactly(temp.resolve("image/database-test-image.json")
            + " names the tag 202612181000-3f9a0c41b2de, but the references hold old; run the build");
    }

    @Test
    void theManifestNamesTheDatabasesAndTheirTables()
    {
        TestImagesConfiguration configuration = configuration(image());
        ConfigurationCheck.CheckedImage checked = Objects.requireNonNull(ConfigurationCheck.check(configuration, "shop", null).image());

        assertThat(TestImageFlow.manifest(configuration, checked).json("202612181000-3f9a0c41b2de")).isEqualTo("""
            {
              "formatVersion": 1,
              "engine": "mysql",
              "image": {
                "repository": "registry.example.com/team/shop-mysql",
                "tag": "202612181000-3f9a0c41b2de"
              },
              "credentials": {
                "user": "test",
                "password": "test",
                "database": "shop"
              },
              "databases": [
                {
                  "name": "shop",
                  "schemaName": "shop",
                  "dataTables": [
                    "currencies"
                  ],
                  "historyTables": [
                    "flyway_schema_history"
                  ]
                }
              ]
            }
            """);
        DatabaseTestImageManifest manifest = DatabaseTestImageManifest.parse(TestImageFlow.manifest(configuration, checked).json("202612181000-3f9a0c41b2de"));
        assertThat(manifest.engine()).isEqualTo(Engine.MYSQL);
        assertThat(manifest.image().reference()).isEqualTo("registry.example.com/team/shop-mysql:202612181000-3f9a0c41b2de");
        assertThat(manifest.credentials()).isEqualTo(new org.framefork.database.test.image.manifest.Credentials("test", "test", "shop", null));
        assertThat(manifest.databases()).containsExactly(
            new org.framefork.database.test.image.manifest.Database("shop", "shop", List.of("currencies"), List.of("flyway_schema_history")));
    }

    @Test
    void aChangedSettingMakesTheWorkingDirectoryStale() throws IOException
    {
        writeBuild(configuration(image()), new GeneratedScripts("SELECT 1;\n", null, null), "old");

        TestImagesConfiguration.Image initScripts = image();
        initScripts = new TestImagesConfiguration.Image(initScripts.name(), initScripts.databases(), initScripts.before(), initScripts.after(), initScripts.container(),
            "init-scripts", null, initScripts.credentials(), initScripts.workingDirectory(), initScripts.references(), initScripts.archiveRules());
        assertThat(DatabaseTestImages.validate(configuration(initScripts), "shop", log)).containsExactly(settingsChanged());

        Files.writeString(before, "CREATE USER other;\n");
        assertThat(DatabaseTestImages.validate(configuration(image()), "shop", log)).as("a changed before file").containsExactly(settingsChanged());
    }

    private String settingsChanged()
    {
        return "The configuration changed since the build that wrote " + temp.resolve("image") + ": the base image or the Dockerfile, the credentials, the platforms, the"
            + " bake mode, or a before or after file. Run DatabaseTestImages.build for the image shop";
    }

    /** A release that changes only the text of the generated files keeps the image valid, as the content hash does not cover that text. */
    @Test
    void theGeneratedFilesOfAnotherLibraryVersionWithTheSameBakeProcedureAreAccepted() throws IOException
    {
        Path directory = temp.resolve("image");
        writeBuild(configuration(image()), new GeneratedScripts("SELECT 1;\n", null, null), "old");
        Path marker = directory.resolve(".database-test-image");
        String current = Files.readString(marker);
        Files.writeString(marker, current.replaceFirst("version=.*", "version=0.0.1"));
        Files.writeString(directory.resolve("bake.sh"), "# reworded by 0.0.1\n", java.nio.file.StandardOpenOption.APPEND);

        assertThat(DatabaseTestImages.validate(configuration(image()), "shop", log)).isEmpty();
        assertThat(infos).containsExactly("Test image shop: configuration and working directory are up to date (tag old); database-test-image 0.0.1 wrote its"
            + " generated files, and this version bakes the same image, so the next build rewrites them");

        Files.writeString(marker, current.replaceFirst("version=.*", "version=0.0.1").replaceFirst("bakeProcedure=.*", "bakeProcedure=0"));
        assertThat(DatabaseTestImages.validate(configuration(image()), "shop", log, "buildShopTestImage")).singleElement().asString()
            .startsWith("The working directory " + directory + " was written by database-test-image 0.0.1 with bake procedure 0; this is ")
            .endsWith(" with bake procedure 1, which builds a different image. Run buildShopTestImage to rebuild it");

        Files.writeString(marker, "Generated by database-test-image. Every build deletes this directory and writes it again.\n");
        assertThat(DatabaseTestImages.validate(configuration(image()), "shop", log, "buildShopTestImage")).containsExactly("The working directory " + directory
            + " was written before database-test-image recorded its version in .database-test-image. Run buildShopTestImage once; the image gets a new tag, as the"
            + " tag now hashes what decides the database instead of the generated files");
    }

    @Test
    void aReformattedManifestIsStillTheSameManifest() throws IOException
    {
        Path manifest = temp.resolve("image/database-test-image.json");
        writeBuild(configuration(image()), new GeneratedScripts("SELECT 1;\n", null, null), "old");
        Files.writeString(manifest, Files.readString(manifest).replaceAll("\\s+", ""));

        assertThat(DatabaseTestImages.validate(configuration(image()), "shop", log)).isEmpty();
    }

    @Test
    void everyProblemIsOneLineAndAllComeInOneRun() throws IOException
    {
        Path otherReference = Files.writeString(temp.resolve("compose.yaml"), "image: shop:old\nimage: shop:older\n");
        TestImagesConfiguration.Database database = new TestImagesConfiguration.Database("shop", "production", null, List.of("orders", "order_*"), List.of("*_tmp"),
            Set.of("TABLE", "TABEL"), List.of(
                new TestImagesConfiguration.DataTable("currencies", null, null, false),
                new TestImagesConfiguration.DataTable("order_tmp", null, null, false),
                new TestImagesConfiguration.DataTable("flyway_schema_history", "1 = 1", null, true)));
        TestImagesConfiguration.Image image = new TestImagesConfiguration.Image("Shop", List.of(database), List.of(temp.resolve("missing.sql").toFile(), new File("relative.sql")),
            List.of(), new TestImagesConfiguration.Container("registry.example.com/Team/shop", "mysql:8.4.10", null, List.of("amd64")), "baked", "erase",
            new TestImagesConfiguration.Credentials("test", "test", "shop", null), temp.resolve("image").toFile(), List.of(
                new TestImagesConfiguration.ConstantReference(reference.toFile(), "POSTGRES_IMAGE_TAG"),
                new TestImagesConfiguration.RegexReference(otherReference.toFile(), "^image: shop:(\\S+)$"),
                new TestImagesConfiguration.ConstantReference(temp.resolve("image/Tag.java").toFile(), "TAG")),
            List.of(
                new TestImagesConfiguration.ArchiveRule(temp.resolve("db/nothing").toFile(), archive.toFile(), "3 moons", null,
                    List.of(new TestImagesConfiguration.AppliedOn("tenant", null, null)))));
        TestImagesConfiguration.Image other = new TestImagesConfiguration.Image("other", List.of(), List.of(), List.of(),
            new TestImagesConfiguration.Container("registry.example.com/team/other", "mysql:8.4.10", null, null), null, null,
            new TestImagesConfiguration.Credentials("test", "test", "shop", null), temp.resolve("image").toFile(), List.of(),
            List.of(new TestImagesConfiguration.ArchiveRule(temp.resolve("db/nothing").toFile(), archive.toFile(), "1 year", null, List.of())));
        TestImagesConfiguration configuration = new TestImagesConfiguration(List.of(
            new TestImagesConfiguration.Jdbc("production", "mysql", UNREACHABLE + "?user=root", "reader", TestImagesConfiguration.Timeouts.DEFAULTS),
            new TestImagesConfiguration.Jdbc("production", "mysql", UNREACHABLE, "reader", TestImagesConfiguration.Timeouts.DEFAULTS),
            new TestImagesConfiguration.Jdbc("tenant", "oracle", UNREACHABLE, "reader", TestImagesConfiguration.Timeouts.DEFAULTS)), List.of(image, other));

        List<String> problems = DatabaseTestImages.validate(configuration, "Shop", log);

        assertThat(problems).allSatisfy(problem -> assertThat(problem).doesNotContain("\n"));
        assertThat(problems).containsExactlyInAnyOrder(
            "Two connections are named production",
            "The image name Shop does not match [a-z][A-Za-z0-9]*, which task names need",
            "production.shop: the kind 'TABEL' is none of " + kindNames(),
            "The platform 'amd64' is not <os>/<architecture>, such as linux/amd64 or linux/arm64",
            "The bake mode 'baked' is none of data-dir, init-scripts",
            "The before file " + temp.resolve("missing.sql") + " does not exist",
            "The path relative.sql of the before file is relative; the configuration needs absolute paths",
            "The repository registry.example.com/Team/shop has the path component 'Team'; a component is lower-case letters and digits, separated by '.', '_', '__' or dashes",
            "The definers setting 'erase' is none of keep, rewrite",
            reference + ": constant POSTGRES_IMAGE_TAG: matches 0 times, it must match exactly once",
            otherReference + ": regex ^image: shop:(\\S+)$: matches 2 times, it must match exactly once",
            temp.resolve("image/Tag.java") + ": constant TAG: the file does not exist",
            "Archive rule 1: the source folder " + temp.resolve("db/nothing") + " does not exist, and no earlier rule creates it",
            "Archive rule 1: The age '3 moons' is not '<number> <unit>' with the unit day, week, month or year, such as '3 months'",
            "Connection tenant: the engine 'oracle' is none of mysql, postgres",
            "The input " + temp.resolve("image/Tag.java") + " is inside the working directory " + temp.resolve("image") + ", which every build deletes; move it out",
            "The images Shop and other share the working directory " + temp.resolve("image") + "; give each its own",
            "The images Shop and other both archive from " + temp.resolve("db/nothing")
                + "; the second image would never check the files that the first one moved, so let one image archive that folder");
    }

    @Test
    void anImageMayNotWriteIntoTheWorkingDirectoryOrTheReferencesOfAnother() throws IOException
    {
        Path otherInput = temp.resolve("image/Other.java");
        TestImagesConfiguration.Image other = otherImage(temp.resolve("image/nested"), List.of(
            new TestImagesConfiguration.RegexReference(reference.toFile(), "MYSQL_IMAGE_TAG = \"(\\w+)\""),
            new TestImagesConfiguration.ConstantReference(otherInput.toFile(), "TAG")));

        assertThat(DatabaseTestImages.validate(new TestImagesConfiguration(List.of(connection("production")), List.of(image(), other)), "shop", log))
            .containsExactlyInAnyOrder(
                "The images shop and other have nested working directories, " + temp.resolve("image") + " and " + temp.resolve("image/nested")
                    + ", and the build of each deletes the files of the other; give each a folder of its own",
                "The input " + otherInput + " of the image other is inside the working directory " + temp.resolve("image") + " of the image shop, which every"
                    + " build of shop deletes; move it out",
                "The images shop and other both write their tag into the same place of " + reference + "; give each image a reference of its own");
    }

    @Test
    void anImageMayNotKeepItsInputsInTheWorkingDirectoryOfAnother()
    {
        TestImagesConfiguration.Image other = otherImage(temp.resolve("db"), List.of());

        assertThat(DatabaseTestImages.validate(new TestImagesConfiguration(List.of(connection("production")), List.of(image(), other)), "shop", log))
            .containsExactlyInAnyOrder(
                "The input " + migrations + " of the image shop is inside the working directory " + temp.resolve("db") + " of the image other, which every"
                    + " build of other deletes; move it out",
                "The input " + archive + " of the image shop is inside the working directory " + temp.resolve("db") + " of the image other, which every"
                    + " build of other deletes; move it out");
    }

    @Test
    void aBeforeFileIsNoDirectory()
    {
        TestImagesConfiguration.Image image = image();
        image = new TestImagesConfiguration.Image(image.name(), image.databases(), List.of(migrations.toFile()), image.after(), image.container(), image.bake(),
            image.definers(), image.credentials(), image.workingDirectory(), image.references(), image.archiveRules());

        assertThat(DatabaseTestImages.validate(configuration(image), "shop", log)).containsExactly("The before file " + migrations + " is a directory; name each file in it");
    }

    private static TestImagesConfiguration.Image otherImage(Path workingDirectory, List<TestImagesConfiguration.Reference> references)
    {
        return new TestImagesConfiguration.Image("other", List.of(), List.of(), List.of(),
            new TestImagesConfiguration.Container("registry.example.com/team/other", "mysql:8.4.10", null, null), null, null,
            new TestImagesConfiguration.Credentials("test", "test", "shop", null), workingDirectory.toFile(), references, List.of());
    }

    @Test
    void theOptionsThatNeedTheCatalogAreCheckedByNameOnly()
    {
        TestImagesConfiguration.Database database = new TestImagesConfiguration.Database("shop", "production", null, List.of("orders", "order_*"), List.of("*_tmp"), null,
            List.of(
                new TestImagesConfiguration.DataTable("orders", null, null, false),
                new TestImagesConfiguration.DataTable("order_lines", "id < 10", 50, false),
                new TestImagesConfiguration.DataTable("order_tmp", null, null, false),
                new TestImagesConfiguration.DataTable("currencies", "SLEEP(10) = 0", 20_000, false),
                new TestImagesConfiguration.DataTable("flyway_schema_history", "1 = 1", null, true)));

        assertThat(DatabaseTestImages.validate(configuration(withDatabases(image(), database)), "shop", log)).containsExactlyInAnyOrder(
            "production.shop: the data table order_tmp is not selected by the includes and excludes; include it, or remove it from the data tables",
            "production.shop: the data table currencies is not selected by the includes and excludes; include it, or remove it from the data tables",
            "production.shop: maxRows of the data table currencies is 20000; it must be from 1 to 10000",
            "production.shop: the where of the data table currencies names SLEEP, which a where condition may not use",
            "production.shop: the history table flyway_schema_history has a where; a history is always copied whole");
    }

    @Test
    void anArchiveRuleThatChecksOtherHistoriesWarnsWhenTheImagesOwnIsNotAmongThem() throws IOException
    {
        TestImagesConfiguration.Image image = withRules(image(), new TestImagesConfiguration.ArchiveRule(migrations.toFile(), archive.toFile(), "3 months", null,
            List.of(new TestImagesConfiguration.AppliedOn("tenant", "shop_sk", null))));
        TestImagesConfiguration configuration = new TestImagesConfiguration(List.of(connection("production"), connection("tenant")), List.of(image));

        assertThat(DatabaseTestImages.validate(configuration, "shop", log)).hasSize(1);
        assertThat(warnings).containsExactly("Archive rule 1: the production histories it checks do not include the image's own history"
            + " production.shop.flyway_schema_history; a migration that only the image's database lacks could move");
    }

    @Test
    void chainedRulesSeeTheFoldersOfEarlierRules()
    {
        Path second = temp.resolve("db/archive-2/old");
        TestImagesConfiguration.Image image = withRules(image(),
            new TestImagesConfiguration.ArchiveRule(migrations.toFile(), archive.toFile(), "3 months", null, List.of()),
            new TestImagesConfiguration.ArchiveRule(archive.toFile(), second.toFile(), "1 year", null, List.of()));
        assertThat(DatabaseTestImages.validate(configuration(image), "shop", log)).containsExactly(
            "Archive rule 2: the target folder " + second + " does not exist, and neither does its parent folder");
    }

    @Test
    void aRuleWithoutAHistoryNeedsExactlyOneMarkedTable()
    {
        TestImagesConfiguration.Database database = new TestImagesConfiguration.Database("shop", "production", null, List.of("orders"), List.of(), null, List.of());
        TestImagesConfiguration.Image image = withDatabases(image(), database);
        assertThat(DatabaseTestImages.validate(configuration(image), "shop", log)).containsExactly(
            "Archive rule 1: name the history it checks, because the image marks 0 history tables; mark the Flyway history as a data table with migrationHistory");

        TestImagesConfiguration.Image named = withRules(image, new TestImagesConfiguration.ArchiveRule(migrations.toFile(), archive.toFile(), "3 months",
            new TestImagesConfiguration.History("shop", "orders"), List.of()));
        assertThat(DatabaseTestImages.validate(configuration(named), "shop", log)).containsExactly(
            "Archive rule 1: its history shop.orders is not a data table of the database marked as migration history");
    }

    @Test
    void anUnknownImageNamesTheImages()
    {
        assertThat(DatabaseTestImages.validate(configuration(image()), "shopp", log)).containsExactly("There is no image shopp; the images are [shop]");
    }

    @Test
    void aBuildChecksTheReferencesBeforeItConnects() throws IOException
    {
        Files.writeString(reference, "class IntegrationTestBase {}\n");

        assertThatThrownBy(() -> DatabaseTestImages.build(configuration(image()), "shop", false, options()))
            .isInstanceOf(TestImageException.class)
            .hasMessage(reference + ": constant MYSQL_IMAGE_TAG: matches 0 times, it must match exactly once");
    }

    @Test
    void aFailedConnectionLeavesReferencesAndMigrationsAlone() throws IOException
    {
        String referenceBefore = Files.readString(reference);

        assertThatThrownBy(() -> DatabaseTestImages.build(configuration(image()), "shop", false, options()))
            .isInstanceOf(TestImageException.class)
            .hasMessageStartingWith("Connection production: ");
        assertThatThrownBy(() -> DatabaseTestImages.archive(configuration(image()), "shop", options()))
            .isInstanceOf(TestImageException.class)
            .hasMessageStartingWith("Connection production: ");

        assertThat(Files.readString(reference)).isEqualTo(referenceBefore);
        assertThat(migrations.toFile().list()).containsExactlyInAnyOrder("V202401010000__first.sql", "V202402010000__second.sql");
        assertThat(archive).doesNotExist();
        assertThat(temp.resolve("image")).doesNotExist();
    }

    @Test
    void anArchiveRunNeedsArchiveRules()
    {
        assertThatThrownBy(() -> DatabaseTestImages.archive(configuration(withRules(image())), "shop", options()))
            .isInstanceOf(TestImageException.class)
            .hasMessage("The image shop has no archive rules");
    }

    @Test
    void aCloudSqlPasswordMustMatchTheAuthentication()
    {
        TestImagesConfiguration.CloudSql cloudSql = new TestImagesConfiguration.CloudSql("production", "mysql", "example-project:europe-west1:shop", "reader", false, null,
            null, null, null, TestImagesConfiguration.Timeouts.DEFAULTS);
        TestImagesConfiguration configuration = new TestImagesConfiguration(List.of(cloudSql), List.of(image()));
        assertThat(DatabaseTestImages.validate(configuration, "shop", log)).containsExactly(
            noEarlierBuild());

        assertThatThrownBy(() -> DatabaseTestImages.build(configuration, "shop", false, options().withPasswords(Map.of())))
            .isInstanceOf(TestImageException.class)
            .hasMessage("Connection production: the connection signs in with a password, but none was given");
        assertThatThrownBy(() -> DatabaseTestImages.build(new TestImagesConfiguration(List.of(new TestImagesConfiguration.CloudSql("production", "mysql",
            "example-project:europe-west1:shop", "reader", true, null, null, null, null, TestImagesConfiguration.Timeouts.DEFAULTS)), List.of(image())), "shop", false, options()))
            .isInstanceOf(TestImageException.class)
            .hasMessage("Connection production: a password was given, but the connection signs in with IAM authentication; turn IAM authentication off, or give no password");
    }

    /** In CI the password variable is unset, so the sign-in mode is unknown, and the IAM user name rules would refuse a password user's name. */
    @Test
    void anUnknownSignInModeSkipsTheChecksThatDependOnItOnlyInValidate()
    {
        String noEarlierBuild = noEarlierBuild();
        String uppercase = "Connection production: Cloud SQL names IAM users in lowercase, so use 'reader', not 'Reader'";
        assertThat(DatabaseTestImages.validate(cloudSql(null, null), "shop", log)).containsExactly(noEarlierBuild);
        assertThat(DatabaseTestImages.validate(cloudSql(null, "reader@example-project.iam.gserviceaccount.com"), "shop", log)).containsExactly(noEarlierBuild);
        assertThat(DatabaseTestImages.validate(cloudSql(true, null), "shop", log)).containsExactly(uppercase);

        assertThatThrownBy(() -> DatabaseTestImages.build(cloudSql(null, null), "shop", false, options().withPasswords(Map.of())))
            .isInstanceOf(TestImageException.class)
            .hasMessage(uppercase);
        assertThatThrownBy(() -> DatabaseTestImages.archive(cloudSql(null, "reader@example-project.iam.gserviceaccount.com"), "shop", options()))
            .isInstanceOf(TestImageException.class)
            .hasMessage("Connection production: impersonating a service account needs IAM authentication; remove the password");
    }

    /**
     * Without a user name, IAM authentication looks for the Google account. In tests the application default credentials are a file that does not exist, so
     * the build fails before any connection is made, and nothing reaches Google.
     */
    @Test
    void aMissingUserNameIsTakenFromTheGoogleAccountOnlyInABuild()
    {
        String noEarlierBuild = noEarlierBuild();
        assertThat(DatabaseTestImages.validate(cloudSql(true, null, null), "shop", log)).containsExactly(noEarlierBuild);
        assertThat(DatabaseTestImages.validate(cloudSql(null, null, null), "shop", log)).containsExactly(noEarlierBuild);
        assertThat(DatabaseTestImages.validate(cloudSql(false, null, null), "shop", log))
            .containsExactly("Connection production: a connection that signs in with a password needs a username");

        String variable = System.getenv("GOOGLE_APPLICATION_CREDENTIALS");
        assertThat(variable).as("the test task sets it to a file that does not exist").isNotNull();
        assertThat(Path.of(variable)).doesNotExist();
        assertThatThrownBy(() -> DatabaseTestImages.build(cloudSql(true, null, null), "shop", false, options().withPasswords(Map.of())))
            .isInstanceOf(TestImageException.class)
            .hasMessage("Connection production: the connection names no user, and the Google account of its IAM authentication cannot be found: the file "
                + variable + " that GOOGLE_APPLICATION_CREDENTIALS names does not exist. Set the connection's username to skip this lookup");
    }

    private TestImagesConfiguration cloudSql(@Nullable Boolean iamAuthentication, @Nullable String impersonate)
    {
        return cloudSql(iamAuthentication, impersonate, "Reader");
    }

    /** With no credentials file, so the application default credentials of the test task apply, which do not exist. */
    private TestImagesConfiguration cloudSql(@Nullable Boolean iamAuthentication, @Nullable String impersonate, @Nullable String username)
    {
        return new TestImagesConfiguration(List.of(new TestImagesConfiguration.CloudSql("production", "mysql", "example-project:europe-west1:shop", username,
            iamAuthentication, null, username == null ? null : temp.resolve("no-credentials.json").toFile(), impersonate, null, TestImagesConfiguration.Timeouts.DEFAULTS)),
            List.of(image()));
    }

    @Test
    void aJdbcUrlWithCredentialsIsAProblem()
    {
        TestImagesConfiguration configuration = new TestImagesConfiguration(List.of(new TestImagesConfiguration.Jdbc("production", "mysql", UNREACHABLE + "?user=root",
            "reader", TestImagesConfiguration.Timeouts.DEFAULTS)), List.of(image()));
        assertThat(DatabaseTestImages.validate(configuration, "shop", log)).containsExactly("Connection production: the URL holds the parameters user, and a URL may hold"
            + " no password; set username and password on the connection instead");
    }

    @Test
    void theRunOptionsShowNoPassword()
    {
        RunOptions options = options().withDocker(new RunOptions.Docker("docker", Map.of("DOCKER_AUTH", "secret-value")));
        assertThat(options.toString()).contains("passwords for [production]").doesNotContain("secret-value").doesNotContain("source-password");
        assertThat(new TestImagesConfiguration.Credentials("test", "image-password", "shop", "root-password").toString()).doesNotContain("password");
    }

    private RunOptions options()
    {
        return RunOptions.of(Map.of("production", "source-password"), log)
            .withDocker(new RunOptions.Docker(temp.resolve("no-docker").toString(), Map.of("PATH", "/nonexistent")));
    }

    private static String kindNames()
    {
        return java.util.stream.Stream.of(org.framefork.schema.dump.ObjectKind.values()).map(Enum::name).collect(java.util.stream.Collectors.joining(", "));
    }

    private TestImagesConfiguration configuration(TestImagesConfiguration.Image image)
    {
        return new TestImagesConfiguration(List.of(connection("production")), List.of(image));
    }

    private static TestImagesConfiguration.Jdbc connection(String name)
    {
        return new TestImagesConfiguration.Jdbc(name, "mysql", UNREACHABLE, "reader", new TestImagesConfiguration.Timeouts(Duration.ofSeconds(2), Duration.ofSeconds(2),
            Duration.ofSeconds(2)));
    }

    private TestImagesConfiguration.Image image()
    {
        TestImagesConfiguration.Database database = new TestImagesConfiguration.Database("shop", "production", null, List.of("orders", "currencies"), List.of(), null,
            List.of(new TestImagesConfiguration.DataTable("currencies", null, null, false), new TestImagesConfiguration.DataTable("flyway_schema_history", null, null, true)));
        return new TestImagesConfiguration.Image("shop", List.of(database), List.of(before.toFile()), List.of(),
            new TestImagesConfiguration.Container("registry.example.com/team/shop-mysql", "mysql:8.4.10", null, null), null, null,
            new TestImagesConfiguration.Credentials("test", "test", "shop", null), temp.resolve("image").toFile(),
            List.of(new TestImagesConfiguration.ConstantReference(reference.toFile(), "MYSQL_IMAGE_TAG")),
            List.of(new TestImagesConfiguration.ArchiveRule(migrations.toFile(), archive.toFile(), "3 months", null, List.of())));
    }

    private static TestImagesConfiguration.Image withDatabases(TestImagesConfiguration.Image image, TestImagesConfiguration.Database... databases)
    {
        return new TestImagesConfiguration.Image(image.name(), List.of(databases), image.before(), image.after(), image.container(), image.bake(), image.definers(),
            image.credentials(), image.workingDirectory(), image.references(), image.archiveRules());
    }

    private static TestImagesConfiguration.Image withRules(TestImagesConfiguration.Image image, TestImagesConfiguration.ArchiveRule... rules)
    {
        return new TestImagesConfiguration.Image(image.name(), image.databases(), image.before(), image.after(), image.container(), image.bake(), image.definers(),
            image.credentials(), image.workingDirectory(), image.references(), List.of(rules));
    }
}
