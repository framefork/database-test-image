package org.framefork.database.test.image.gradle.testing;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.List;
import org.gradle.testkit.runner.BuildResult;
import org.gradle.testkit.runner.TaskOutcome;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The DSL in Kotlin and in Groovy, the validate task and its class path, without Docker and without a database. A fresh project has no working directory,
 * so validate reports exactly that, and nothing about the rest of the configuration.
 */
class PluginConfigurationTest
{

    static final String KOTLIN_DSL = """
        databaseTestImages {
            connections {
                mysql("shopProduction") {
                    jdbc {
                        url = providers.environmentVariable("SHOP_DB_URL")
                        username = "reader"
                        password = providers.environmentVariable("SHOP_DB_PASSWORD")
                    }
                }
                mysql("shopSkProduction") {
                    cloudSql {
                        instance = "example-project:europe-west1:shop-sk"
                        username = "reader"
                        ipType = "private"
                        // Invalid, so no test can reach a Google service with the credentials of the machine.
                        credentialsFile = file("invalid-credentials.json")
                    }
                    statementTimeout = java.time.Duration.ofSeconds(20)
                }
            }
            images {
                register("shop") {
                    databases {
                        register("shop") {
                            connection = "shopProduction"
                            schemaName = "shop"
                            schema {
                                include("orders", "order_*", "currencies", "countries")
                                exclude("*_tmp_*")
                                kinds = setOf("TABLE", "VIEW", "FUNCTION", "TRIGGER")
                            }
                            data {
                                table("currencies")
                                table("countries") { where = "iso_code IN ('CZ', 'SK')"; maxRows = 50 }
                                table("flyway_schema_history") { migrationHistory = true }
                            }
                        }
                    }
                    before.from("sql/before.sql")
                    after.from("sql/after.sql")
                    image {
                        repository = "registry.example.com/team/shop-mysql"
                        base = "mysql:8.4.10"
                        platforms = listOf("linux/amd64", "linux/arm64")
                    }
                    bake = "data-dir"
                    definers = "keep"
                    credentials { user = "test"; password = "test"; database = "shop" }
                    workingDirectory = layout.projectDirectory.dir("src/test/docker/shop")
                    references {
                        constant("src/test/java/com/example/IntegrationTestBase.java", "MYSQL_IMAGE_TAG")
                        regex("compose.yaml", ""\"^\\s+image: registry\\.example\\.com/team/shop-mysql:(\\S+)$""\")
                    }
                    archive {
                        rule {
                            source = layout.projectDirectory.dir("src/main/resources/db/migration")
                            target = layout.projectDirectory.dir("src/main/resources/db/archive")
                            olderThan = "3 months"
                            history("shop", "flyway_schema_history")
                            appliedOn("shopProduction")
                            appliedOn("shopSkProduction", "shop_sk")
                        }
                    }
                }
            }
        }
        """;

    static final String GROOVY_DSL = """
        databaseTestImages {
            connections {
                mysql('shopProduction') {
                    jdbc {
                        url = providers.environmentVariable('SHOP_DB_URL')
                        username = 'reader'
                        password = providers.environmentVariable('SHOP_DB_PASSWORD')
                    }
                }
                mysql('shopSkProduction') {
                    cloudSql {
                        instance = 'example-project:europe-west1:shop-sk'
                        username = 'reader'
                        ipType = 'private'
                        credentialsFile = file('invalid-credentials.json')
                    }
                    statementTimeout = java.time.Duration.ofSeconds(20)
                }
            }
            images {
                shop {
                    databases {
                        shop {
                            connection = 'shopProduction'
                            schemaName = 'shop'
                            schema {
                                include('orders', 'order_*', 'currencies', 'countries')
                                exclude('*_tmp_*')
                                kinds = ['TABLE', 'VIEW', 'FUNCTION', 'TRIGGER'] as Set
                            }
                            data {
                                table('currencies')
                                table('countries') { where = "iso_code IN ('CZ', 'SK')"; maxRows = 50 }
                                table('flyway_schema_history') { migrationHistory = true }
                            }
                        }
                    }
                    before.from('sql/before.sql')
                    after.from('sql/after.sql')
                    image {
                        repository = 'registry.example.com/team/shop-mysql'
                        base = 'mysql:8.4.10'
                        platforms = ['linux/amd64', 'linux/arm64']
                    }
                    bake = 'data-dir'
                    definers = 'keep'
                    credentials { user = 'test'; password = 'test'; database = 'shop' }
                    workingDirectory = layout.projectDirectory.dir('src/test/docker/shop')
                    references {
                        constant('src/test/java/com/example/IntegrationTestBase.java', 'MYSQL_IMAGE_TAG')
                        regex('compose.yaml', '^\\\\s+image: registry\\\\.example\\\\.com/team/shop-mysql:(\\\\S+)$')
                    }
                    archive {
                        rule {
                            source = layout.projectDirectory.dir('src/main/resources/db/migration')
                            target = layout.projectDirectory.dir('src/main/resources/db/archive')
                            olderThan = '3 months'
                            history('shop', 'flyway_schema_history')
                            appliedOn('shopProduction')
                            appliedOn('shopSkProduction', 'shop_sk')
                        }
                    }
                }
            }
        }
        """;

    static final String NO_WORKING_DIRECTORY = "src/test/docker/shop holds no build yet. Run buildShopTestImage (or buildTestImages) once and commit the directory,"
        + " except init.d/; until then, this check fails";

    static final String MANIFEST_FILE = "src/test/docker/shop/database-test-image.json";

    /** A manifest as a build of the shop image writes it. */
    static final String MANIFEST = """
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
                "countries",
                "currencies"
              ],
              "historyTables": [
                "flyway_schema_history"
              ]
            }
          ]
        }
        """;

    /** What the print tasks print for {@link #MANIFEST}. */
    static final String PRINTED_MANIFEST = "MANIFEST registry.example.com/team/shop-mysql:202612181000-3f9a0c41b2de [shop [countries, currencies] [flyway_schema_history]]";

    /** A task that prints the image reference and the tables of the shop image's manifest, read while the build is configured, or that it has none. */
    static final String PRINT_MANIFEST_KOTLIN = """

        tasks.register("printManifest") {
            val manifest = databaseTestImages.images["shop"].manifest
            doLast {
                val read = manifest.orNull
                if (read == null) {
                    println("MANIFEST none")
                } else {
                    println("MANIFEST " + read.image().reference() + " " + read.databases().map { it.schemaName() + " " + it.dataTables() + " " + it.historyTables() })
                }
            }
        }
        """;

    static final String PRINT_MANIFEST_GROOVY = """

        tasks.register('printManifest') {
            def manifest = databaseTestImages.images['shop'].manifest
            doLast {
                def read = manifest.get()
                println('MANIFEST ' + read.image().reference() + ' ' + read.databases().collect { it.schemaName() + ' ' + it.dataTables() + ' ' + it.historyTables() })
            }
        }
        """;

    /** A task that prints the image reference of the shop image's required manifest. */
    static final String PRINT_REQUIRED_MANIFEST_KOTLIN = """

        tasks.register("printRequiredManifest") {
            val image = databaseTestImages.images["shop"].requiredManifest.map { it.image().reference() }
            doLast {
                println("REQUIRED MANIFEST " + image.get())
            }
        }
        """;

    static final String PRINT_REQUIRED_MANIFEST_GROOVY = """

        tasks.register('printRequiredManifest') {
            def image = databaseTestImages.images['shop'].requiredManifest.map { it.image().reference() }
            doLast {
                println('REQUIRED MANIFEST ' + image.get())
            }
        }
        """;

    static final String PRINTED_REQUIRED_MANIFEST = "REQUIRED MANIFEST registry.example.com/team/shop-mysql:202612181000-3f9a0c41b2de";

    static final String NO_MANIFEST = "The manifest of image shop does not exist yet; run buildShopTestImage (or buildTestImages) and commit the working directory.";

    /** The line the plugin logs at info level when it reads a manifest with Gson, which the plugin brings onto the build script class path. */
    static final String READ_WITH_GSON = "with the JSON library gson";

    @TempDir
    Path dir;

    @Test
    void theKotlinDslConfiguresTheImageAndValidateFindsTheMissingWorkingDirectory()
    {
        ConsumerBuild build = files(new ConsumerBuild(dir).settings().buildScript("", KOTLIN_DSL));

        BuildResult result = build.buildAndFail("validateShopTestImage", ConsumerBuild.CONFIGURATION_CACHE[0], ConsumerBuild.CONFIGURATION_CACHE[1]);

        assertThat(result.task(":validateShopTestImage").getOutcome()).isEqualTo(TaskOutcome.FAILED);
        assertOnlyTheWorkingDirectoryIsMissing(result);
        assertThat(build.buildAndFail("validateShopTestImage", ConsumerBuild.CONFIGURATION_CACHE[0], ConsumerBuild.CONFIGURATION_CACHE[1]).getOutput())
            .contains("Reusing configuration cache.", NO_WORKING_DIRECTORY);
    }

    @Test
    void theGroovyDslConfiguresTheSameImage()
    {
        ConsumerBuild build = new ConsumerBuild(dir).settings();
        build.write("build.gradle", """
            plugins {
                id 'org.framefork.database-test-image' version '%s'
            }

            repositories {
                maven { url = uri('%s') }
                mavenCentral()
            }

            %s
            """.formatted(ConsumerBuild.PLUGIN_VERSION, Path.of(ConsumerBuild.REPOSITORY).toUri(), GROOVY_DSL));
        files(build);

        BuildResult result = build.buildAndFail("validateShopTestImage");

        assertThat(result.task(":validateShopTestImage").getOutcome()).isEqualTo(TaskOutcome.FAILED);
        assertOnlyTheWorkingDirectoryIsMissing(result);
    }

    @Test
    void theKotlinDslReadsTheManifestOfAnImage()
    {
        ConsumerBuild build = files(new ConsumerBuild(dir).settings().buildScript("", KOTLIN_DSL + PRINT_MANIFEST_KOTLIN));

        assertThat(build.build("printManifest", ConsumerBuild.CONFIGURATION_CACHE[0], ConsumerBuild.CONFIGURATION_CACHE[1]).getOutput()).contains("MANIFEST none");

        build.write(MANIFEST_FILE, MANIFEST);
        assertThat(build.build("printManifest", "--info", ConsumerBuild.CONFIGURATION_CACHE[0], ConsumerBuild.CONFIGURATION_CACHE[1]).getOutput())
            .contains(PRINTED_MANIFEST, "Read the manifest " + dir.resolve(MANIFEST_FILE) + " " + READ_WITH_GSON);
        assertThat(build.build("printManifest", ConsumerBuild.CONFIGURATION_CACHE[0], ConsumerBuild.CONFIGURATION_CACHE[1]).getOutput())
            .contains("Reusing configuration cache.", PRINTED_MANIFEST);

        // A new build of the image writes another tag; the next build reads it.
        build.write(MANIFEST_FILE, MANIFEST.replace("202612181000-3f9a0c41b2de", "202612191000-0123456789ab"));
        assertThat(build.build("printManifest", ConsumerBuild.CONFIGURATION_CACHE[0], ConsumerBuild.CONFIGURATION_CACHE[1]).getOutput())
            .contains(PRINTED_MANIFEST.replace("202612181000-3f9a0c41b2de", "202612191000-0123456789ab"));
    }

    @Test
    void theGroovyDslReadsTheManifestOfAnImage()
    {
        ConsumerBuild build = new ConsumerBuild(dir).settings();
        build.write("build.gradle", """
            plugins {
                id 'org.framefork.database-test-image' version '%s'
            }

            repositories {
                maven { url = uri('%s') }
                mavenCentral()
            }

            %s
            %s
            """.formatted(ConsumerBuild.PLUGIN_VERSION, Path.of(ConsumerBuild.REPOSITORY).toUri(), GROOVY_DSL, PRINT_MANIFEST_GROOVY));
        files(build).write(MANIFEST_FILE, MANIFEST);

        assertThat(build.build("printManifest", ConsumerBuild.CONFIGURATION_CACHE[0], ConsumerBuild.CONFIGURATION_CACHE[1]).getOutput()).contains(PRINTED_MANIFEST);
        assertThat(build.build("printManifest", ConsumerBuild.CONFIGURATION_CACHE[0], ConsumerBuild.CONFIGURATION_CACHE[1]).getOutput())
            .contains("Reusing configuration cache.", PRINTED_MANIFEST);
    }

    /** A consumer test that reads the manifest through the system property, from a relative path that does not exist, and writes what it read. */
    static final String CONSUMER_MANIFEST_TEST = """
        package com.example;

        import static org.junit.jupiter.api.Assertions.assertTrue;

        import java.nio.file.Files;
        import java.nio.file.Path;
        import org.framefork.database.test.image.manifest.DatabaseTestImageManifest;
        import org.junit.jupiter.api.Test;

        class ManifestTest
        {
            @Test
            void theTestTaskNamesTheManifest() throws Exception
            {
                String property = System.getProperty("database-test-image.manifest.shop");
                assertTrue(Path.of(property).isAbsolute(), property);
                DatabaseTestImageManifest manifest = DatabaseTestImageManifest.locate("shop", "no/such/directory");
                Files.writeString(Path.of("build/manifest-read.txt"), property + " " + manifest.image().reference());
            }
        }
        """;

    @Test
    void theTestTasksGetTheManifestOfEachImageAsASystemProperty()
    {
        // With the java plugin, "java" in a Kotlin script is its extension, not the package.
        ConsumerBuild build = files(new ConsumerBuild(dir).settings().buildScript("java",
            KOTLIN_DSL.replace("statementTimeout = java.time.Duration.ofSeconds(20)", "") + PostgresConsumerTest.CONSUMER_TEST_DEPENDENCIES))
            .write("src/test/java/com/example/ManifestTest.java", CONSUMER_MANIFEST_TEST)
            .write(MANIFEST_FILE, MANIFEST);

        BuildResult first = build.build("test", ConsumerBuild.CONFIGURATION_CACHE[0], ConsumerBuild.CONFIGURATION_CACHE[1]);
        assertThat(first.task(":test").getOutcome()).isEqualTo(TaskOutcome.SUCCESS);
        assertThat(build.read("build/manifest-read.txt")).isEqualTo(dir.resolve(MANIFEST_FILE) + " registry.example.com/team/shop-mysql:202612181000-3f9a0c41b2de");

        // A new build of the image writes another tag, so the tests run again and read it.
        build.write(MANIFEST_FILE, MANIFEST.replace("202612181000-3f9a0c41b2de", "202612191000-0123456789ab"));
        BuildResult second = build.build("test", ConsumerBuild.CONFIGURATION_CACHE[0], ConsumerBuild.CONFIGURATION_CACHE[1]);
        assertThat(second.getOutput()).contains("Reusing configuration cache.");
        assertThat(second.task(":test").getOutcome()).isEqualTo(TaskOutcome.SUCCESS);
        assertThat(build.read("build/manifest-read.txt")).isEqualTo(dir.resolve(MANIFEST_FILE) + " registry.example.com/team/shop-mysql:202612191000-0123456789ab");

        assertThat(build.build("test", ConsumerBuild.CONFIGURATION_CACHE[0], ConsumerBuild.CONFIGURATION_CACHE[1]).task(":test").getOutcome())
            .isEqualTo(TaskOutcome.UP_TO_DATE);
    }

    @Test
    void theKotlinDslRequiredManifestNamesTheBuildTaskUntilTheFirstBuild()
    {
        ConsumerBuild build = files(new ConsumerBuild(dir).settings().buildScript("", KOTLIN_DSL + PRINT_REQUIRED_MANIFEST_KOTLIN));

        assertThat(build.buildAndFail("printRequiredManifest", ConsumerBuild.CONFIGURATION_CACHE[0], ConsumerBuild.CONFIGURATION_CACHE[1]).getOutput())
            .contains(NO_MANIFEST + " Expected: " + dir.resolve(MANIFEST_FILE));

        // The task reads the file when it runs, so the entry stored by the failed run stays valid.
        build.write(MANIFEST_FILE, MANIFEST);
        assertThat(build.build("printRequiredManifest", ConsumerBuild.CONFIGURATION_CACHE[0], ConsumerBuild.CONFIGURATION_CACHE[1]).getOutput())
            .contains("Reusing configuration cache.", PRINTED_REQUIRED_MANIFEST);

        build.write(MANIFEST_FILE, MANIFEST.replace("202612181000-3f9a0c41b2de", "202612191000-0123456789ab"));
        assertThat(build.build("printRequiredManifest", ConsumerBuild.CONFIGURATION_CACHE[0], ConsumerBuild.CONFIGURATION_CACHE[1]).getOutput())
            .contains(PRINTED_REQUIRED_MANIFEST.replace("202612181000-3f9a0c41b2de", "202612191000-0123456789ab"));
    }

    @Test
    void theGroovyDslRequiredManifestNamesTheBuildTaskUntilTheFirstBuild()
    {
        ConsumerBuild build = new ConsumerBuild(dir).settings();
        build.write("build.gradle", """
            plugins {
                id 'org.framefork.database-test-image' version '%s'
            }

            repositories {
                maven { url = uri('%s') }
                mavenCentral()
            }

            %s
            %s
            """.formatted(ConsumerBuild.PLUGIN_VERSION, Path.of(ConsumerBuild.REPOSITORY).toUri(), GROOVY_DSL, PRINT_REQUIRED_MANIFEST_GROOVY));
        files(build);

        assertThat(build.buildAndFail("printRequiredManifest", ConsumerBuild.CONFIGURATION_CACHE[0], ConsumerBuild.CONFIGURATION_CACHE[1]).getOutput())
            .contains(NO_MANIFEST + " Expected: " + dir.resolve(MANIFEST_FILE));

        build.write(MANIFEST_FILE, MANIFEST);
        assertThat(build.build("printRequiredManifest", ConsumerBuild.CONFIGURATION_CACHE[0], ConsumerBuild.CONFIGURATION_CACHE[1]).getOutput())
            .contains("Reusing configuration cache.", PRINTED_REQUIRED_MANIFEST);
    }

    @Test
    void aBrokenManifestFailsTheBuildWithTheReadersMessage()
    {
        ConsumerBuild build = files(new ConsumerBuild(dir).settings().buildScript("", KOTLIN_DSL + PRINT_MANIFEST_KOTLIN)).write(MANIFEST_FILE, "{");

        assertThat(build.buildAndFail("printManifest", ConsumerBuild.CONFIGURATION_CACHE[0], ConsumerBuild.CONFIGURATION_CACHE[1]).getOutput())
            .contains("databaseTestImages { images { shop } } cannot read " + dir.resolve(MANIFEST_FILE) + ": The manifest is no valid manifest: ");

        build.write(MANIFEST_FILE, MANIFEST.replace("\"formatVersion\": 1", "\"formatVersion\": 2"));
        assertThat(build.buildAndFail("printManifest", ConsumerBuild.CONFIGURATION_CACHE[0], ConsumerBuild.CONFIGURATION_CACHE[1]).getOutput())
            .contains("databaseTestImages { images { shop } } cannot read " + dir.resolve(MANIFEST_FILE)
                + ": The manifest: formatVersion 2 is unknown to this reader, which reads version 1;");
    }

    @Test
    void checkRunsValidateWithoutResolvingTheDrivers()
    {
        ConsumerBuild build = files(new ConsumerBuild(dir).settings().buildScript("", KOTLIN_DSL + """

            configurations.named("databaseTestImageBuildClasspath") {
                incoming.beforeResolve { throw GradleException("the build class path was resolved") }
            }
            """));

        BuildResult result = build.buildAndFail("check");

        assertThat(result.task(":validateShopTestImage").getOutcome()).isEqualTo(TaskOutcome.FAILED);
        assertThat(result.getOutput()).contains(NO_WORKING_DIRECTORY).doesNotContain("the build class path was resolved");
    }

    @Test
    void onlyTheBuildClassPathHoldsTheDriversAndOnlyTheConnectorsOfCloudSqlEngines()
    {
        ConsumerBuild build = files(new ConsumerBuild(dir).settings().buildScript("", KOTLIN_DSL + """

            tasks.register("printClasspaths") {
                val validate = configurations.named("databaseTestImageValidateClasspath").map { classpath -> classpath.files.map { it.name } }
                val build = configurations.named("databaseTestImageBuildClasspath").map { classpath -> classpath.files.map { it.name } }
                doLast {
                    println("VALIDATE CLASSPATH " + validate.get())
                    println("BUILD CLASSPATH " + build.get())
                }
            }
            """));

        String output = build.build("printClasspaths").getOutput();

        String validate = line(output, "VALIDATE CLASSPATH ");
        String classpath = line(output, "BUILD CLASSPATH ");
        assertThat(validate).contains("database-test-image-" + ConsumerBuild.PLUGIN_VERSION + ".jar", "schema-dump-", "gson-")
            .doesNotContain("mysql-connector-j", "postgresql", "socket-factory");
        assertThat(classpath).contains("database-test-image-" + ConsumerBuild.PLUGIN_VERSION + ".jar", "gson-", "mysql-connector-j-", "postgresql-",
            "mysql-socket-factory-connector-j-8-").doesNotContain("postgres-socket-factory");
    }

    @Test
    void anImageNameThatCannotBeATaskNameFailsTheConfiguration()
    {
        ConsumerBuild build = new ConsumerBuild(dir).settings().buildScript("", """
            databaseTestImages {
                images {
                    register("shop-sk")
                }
            }
            """);

        assertThat(build.buildAndFail("tasks").getOutput())
            .contains("databaseTestImages { images { shop-sk } }: an image name must match [a-z][A-Za-z0-9]*, because the task names hold it.");
    }

    @Test
    void theSecondKindOfConnectionFailsInItsLine()
    {
        ConsumerBuild build = new ConsumerBuild(dir).settings().buildScript("", """
            databaseTestImages {
                connections {
                    mysql("production") {
                        jdbc { url = "jdbc:mysql://db.example.com/shop" }
                        cloudSql { instance = "example-project:europe-west1:shop" }
                    }
                }
            }
            """);

        assertThat(build.buildAndFail("tasks").getOutput())
            .contains("build.gradle.kts' line: 15", "databaseTestImages { connections { production } } configures both jdbc { } and cloudSql { }; keep one of them.");
    }

    @Test
    void aBuildWithoutTheUrlOfItsConnectionSaysWhatIsMissing()
    {
        ConsumerBuild build = files(new ConsumerBuild(dir).settings().buildScript("", KOTLIN_DSL));

        assertThat(build.buildAndFail("buildShopTestImage", "--no-push").getOutput())
            .contains("databaseTestImages { connections { shopProduction { jdbc { url } } } } is not set.");
    }

    /**
     * In CI the password and the user name variables are unset. Validate cannot tell a password connection from IAM authentication then, and must not refuse
     * the user name by the IAM rules of PostgreSQL.
     */
    @Test
    void validateAcceptsCloudSqlConnectionsWhoseSecretsAreNotSetOnThisMachine()
    {
        ConsumerBuild build = new ConsumerBuild(dir).settings().buildScript("", """
            databaseTestImages {
                connections {
                    postgres("withPassword") {
                        cloudSql {
                            instance = "example-project:europe-west1:shop"
                            username = "reader"
                            password = providers.environmentVariable("UNSET_SHOP_DB_PASSWORD")
                            database = "shop"
                            credentialsFile = file("invalid-credentials.json")
                        }
                    }
                    postgres("withoutUser") {
                        cloudSql {
                            instance = "example-project:europe-west1:shop"
                            username = providers.environmentVariable("UNSET_SHOP_DB_USER")
                            database = "shop"
                            credentialsFile = file("invalid-credentials.json")
                        }
                    }
                }
                images {
                    register("shop") {
                        databases {
                            register("shop") {
                                connection = "withPassword"
                                schemaName = "public"
                                schema { include("orders") }
                            }
                            register("billing") {
                                connection = "withoutUser"
                                schemaName = "billing"
                                schema { include("invoices") }
                            }
                        }
                        image {
                            repository = "registry.example.com/team/shop-postgres"
                            base = "postgres:18.7"
                        }
                        credentials { user = "test"; password = "test"; database = "shop" }
                        workingDirectory = layout.projectDirectory.dir("src/test/docker/shop")
                    }
                }
            }
            """).write("invalid-credentials.json", "{}\n");

        BuildResult result = build.buildAndFail("validateShopTestImage");

        assertThat(result.task(":validateShopTestImage").getOutcome()).isEqualTo(TaskOutcome.FAILED);
        assertOnlyTheWorkingDirectoryIsMissing(result);
    }

    @Test
    void aDirectoryIsNoBeforeFile()
    {
        ConsumerBuild build = files(new ConsumerBuild(dir).settings().buildScript("", KOTLIN_DSL.replace("before.from(\"sql/before.sql\")", "before.from(\"sql\")")));

        assertThat(build.buildAndFail("validateShopTestImage").getOutput()).contains("The before file " + dir.resolve("sql") + " is a directory; name each file in it");
    }

    /** Any task can read the references and the migrations, so all run after the build and the archive run; a clean named first still runs first. */
    @Test
    void everyOtherTaskRunsAfterTheBuildAndTheArchiveRun()
    {
        // With the java plugin, "java" in a Kotlin script is its extension, not the package.
        ConsumerBuild build = files(new ConsumerBuild(dir).settings().buildScript("java", KOTLIN_DSL.replace("statementTimeout = java.time.Duration.ofSeconds(20)", "")));

        List<String> order = build.build("clean", "javadoc", "archiveShopMigrations", "buildShopTestImage", "--dry-run").getOutput().lines()
            .filter(line -> line.endsWith(" SKIPPED")).map(line -> line.substring(0, line.indexOf(' '))).toList();

        assertThat(order).containsSubsequence(":clean", ":archiveShopMigrations", ":javadoc");
        assertThat(order).containsSubsequence(":clean", ":buildShopTestImage", ":javadoc");
        assertThat(order).containsSubsequence(":buildShopTestImage", ":compileJava");
    }

    @Test
    void theTasksAreListedWithTheirOptions()
    {
        ConsumerBuild build = files(new ConsumerBuild(dir).settings().buildScript("", KOTLIN_DSL));

        assertThat(build.build("tasks").getOutput()).contains("buildShopTestImage - ", "archiveShopMigrations - ", "validateShopTestImage - ", "buildTestImages - ",
            "validateTestImages - ");
        assertThat(build.build("help", "--task", "buildShopTestImage").getOutput()).contains("--push", "--no-push");
    }

    private static void assertOnlyTheWorkingDirectoryIsMissing(BuildResult result)
    {
        String output = result.getOutput();
        assertThat(output).contains("> The image shop is not valid:", NO_WORKING_DIRECTORY).doesNotContain("Connection ", "databaseTestImages {");
        String afterHeader = output.substring(output.indexOf("> The image shop is not valid:"));
        String problems = afterHeader.substring(afterHeader.indexOf('\n') + 1, afterHeader.indexOf("\n\n"));
        assertThat(problems.lines()).as(problems).hasSize(1);
    }

    private static String line(String output, String prefix)
    {
        return output.lines().filter(candidate -> candidate.startsWith(prefix)).findFirst().orElseThrow();
    }

    /** The files that the DSL names. */
    static ConsumerBuild files(ConsumerBuild build)
    {
        return build
            .write("invalid-credentials.json", "{}\n")
            .write("sql/before.sql", "SELECT 1;\n")
            .write("sql/after.sql", "SELECT 1;\n")
            .write("src/test/java/com/example/IntegrationTestBase.java", "class IntegrationTestBase { static final String MYSQL_IMAGE_TAG = \"old\"; }\n")
            .write("compose.yaml", "services:\n  db:\n    image: registry.example.com/team/shop-mysql:old\n")
            .write("src/main/resources/db/migration/V202401010000__orders.sql", "CREATE TABLE orders (id int PRIMARY KEY);\n")
            .write("src/main/resources/db/archive/.gitkeep", "");
    }
}
