package org.framefork.database.test.image.gradle;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.File;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import org.framefork.database.test.image.TestImagesConfiguration;
import org.framefork.database.test.image.gradle.internal.TestImageWorkActionAccess;
import org.gradle.api.GradleException;
import org.gradle.api.Project;
import org.gradle.testfixtures.ProjectBuilder;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ConfigurationMappingTest
{

    @TempDir
    File dir;

    @Test
    void theExtensionBecomesTheRecordTreeInTheOrderOfNamesAndRules()
    {
        Project project = project();
        DatabaseTestImagesExtension extension = extension(project);
        extension.connections(connections -> {
            connections.mysql("production", connection -> {
                connection.getStatementTimeout().set(Duration.ofSeconds(20));
                connection.jdbc(jdbc -> {
                    jdbc.getUrl().set("jdbc:mysql://db.example.com/shop");
                    jdbc.getUsername().set("reader");
                });
            });
            connections.postgres("billing", connection -> connection.cloudSql(cloudSql -> {
                cloudSql.getInstance().set("example-project:europe-west1:billing");
                cloudSql.getUsername().set("reader@example-project.iam");
                cloudSql.getDatabase().set("billing");
                cloudSql.getIpType().set("private");
            }));
        });
        extension.images(images -> images.register("shop", image -> {
            image.databases(databases -> {
                databases.register("shop", database -> {
                    database.getConnection().set("production");
                    database.schema(schema -> {
                        schema.include("orders", "order_*");
                        schema.exclude("*_tmp_*");
                        schema.getKinds().set(Set.of("TABLE", "VIEW"));
                    });
                    database.data(data -> {
                        data.table("currencies");
                        data.table("countries", table -> {
                            table.getWhere().set("iso_code = 'CZ'");
                            table.getMaxRows().set(50);
                        });
                        data.table("flyway_schema_history", table -> table.getMigrationHistory().set(true));
                    });
                });
                databases.register("audit", database -> {
                    database.getConnection().set("production");
                    database.getSchemaName().set("shop_audit");
                    database.schema(schema -> schema.include("*"));
                });
            });
            image.getBefore().from("sql/before.sql");
            image.image(container -> {
                container.getRepository().set("registry.example.com/team/shop-mysql");
                container.getBase().set("mysql:8.4.10");
            });
            image.credentials(credentials -> {
                credentials.getUser().set("test");
                credentials.getPassword().set("test");
                credentials.getDatabase().set("shop");
            });
            image.getWorkingDirectory().set(project.getLayout().getProjectDirectory().dir("src/test/docker/shop"));
            image.references(references -> {
                references.constant("src/test/java/IntegrationTestBase.java", "MYSQL_IMAGE_TAG");
                references.regex("compose.yaml", "image: shop:(\\S+)$");
            });
            image.archive(archive -> {
                archive.rule(rule -> {
                    rule.getSource().set(project.getLayout().getProjectDirectory().dir("db/migration"));
                    rule.getTarget().set(project.getLayout().getProjectDirectory().dir("db/archive-1"));
                    rule.getOlderThan().set("3 months");
                    rule.history("shop", "flyway_schema_history");
                    rule.appliedOn("production");
                    rule.appliedOn("production", "shop_sk", "history");
                });
                archive.rule(rule -> {
                    rule.getSource().set(project.getLayout().getProjectDirectory().dir("db/archive-1"));
                    rule.getTarget().set(project.getLayout().getProjectDirectory().dir("db/archive-2"));
                    rule.getOlderThan().set("1 year");
                });
            });
        }));

        TestImagesConfiguration configuration = ConfigurationMapping.map(extension, Set.of("production", "billing"));

        assertThat(configuration.connections()).containsExactly(
            new TestImagesConfiguration.CloudSql("billing", "postgres", "example-project:europe-west1:billing", "reader@example-project.iam", null, "private", null, null,
                "billing", TestImagesConfiguration.Timeouts.DEFAULTS),
            new TestImagesConfiguration.Jdbc("production", "mysql", "jdbc:mysql://db.example.com/shop", "reader",
                new TestImagesConfiguration.Timeouts(Duration.ofSeconds(20), Duration.ofSeconds(10), Duration.ofSeconds(30))));
        TestImagesConfiguration.Image image = configuration.images().getFirst();
        assertThat(image.databases()).extracting(TestImagesConfiguration.Database::name).containsExactly("audit", "shop");
        TestImagesConfiguration.Database shop = image.databases().get(1);
        assertThat(shop.schemaName()).isNull();
        assertThat(shop.include()).containsExactly("orders", "order_*");
        assertThat(shop.exclude()).containsExactly("*_tmp_*");
        assertThat(shop.kinds()).containsExactlyInAnyOrder("TABLE", "VIEW");
        assertThat(shop.data()).containsExactly(
            new TestImagesConfiguration.DataTable("countries", "iso_code = 'CZ'", 50, false),
            new TestImagesConfiguration.DataTable("currencies", null, null, false),
            new TestImagesConfiguration.DataTable("flyway_schema_history", null, null, true));
        assertThat(image.databases().getFirst().kinds()).isNull();
        assertThat(image.before()).containsExactly(new File(dir, "sql/before.sql"));
        assertThat(image.container()).isEqualTo(new TestImagesConfiguration.Container("registry.example.com/team/shop-mysql", "mysql:8.4.10", null, null));
        assertThat(image.workingDirectory()).isEqualTo(new File(dir, "src/test/docker/shop"));
        assertThat(image.references()).containsExactly(
            new TestImagesConfiguration.ConstantReference(new File(dir, "src/test/java/IntegrationTestBase.java"), "MYSQL_IMAGE_TAG"),
            new TestImagesConfiguration.RegexReference(new File(dir, "compose.yaml"), "image: shop:(\\S+)$"));
        assertThat(image.archiveRules()).containsExactly(
            new TestImagesConfiguration.ArchiveRule(new File(dir, "db/migration"), new File(dir, "db/archive-1"), "3 months",
                new TestImagesConfiguration.History("shop", "flyway_schema_history"),
                List.of(new TestImagesConfiguration.AppliedOn("production", null, null), new TestImagesConfiguration.AppliedOn("production", "shop_sk", "history"))),
            new TestImagesConfiguration.ArchiveRule(new File(dir, "db/archive-1"), new File(dir, "db/archive-2"), "1 year", null, List.of()));
        assertThat(ConfigurationMapping.connectionsOf(extension.getImages().getByName("shop"))).containsExactly("production");
    }

    @Test
    void aConnectionThatTheTaskDoesNotReadGetsPlaceholdersForValuesFromTheEnvironment()
    {
        Project project = project();
        DatabaseTestImagesExtension extension = extension(project);
        extension.connections(connections -> {
            connections.postgres("production", connection -> connection.jdbc(jdbc -> jdbc.getUrl().set(project.getProviders().environmentVariable("UNSET_TEST_VARIABLE"))));
            connections.mysql("cloud", connection -> connection.cloudSql(cloudSql -> { }));
        });

        // A Cloud SQL user name is optional: without it, IAM authentication takes the one of the Google account.
        assertThat(ConfigurationMapping.map(extension, Set.of()).connections()).containsExactly(
            new TestImagesConfiguration.CloudSql("cloud", "mysql", "unknown:unknown:unknown", null, null, null, null, null, null,
                TestImagesConfiguration.Timeouts.DEFAULTS),
            new TestImagesConfiguration.Jdbc("production", "postgres", "jdbc:postgresql://unknown.invalid/unknown", "unknown", TestImagesConfiguration.Timeouts.DEFAULTS));
        assertThatThrownBy(() -> ConfigurationMapping.map(extension, Set.of("production")))
            .isInstanceOf(GradleException.class)
            .hasMessage("databaseTestImages { connections { production { jdbc { url } } } } is not set.");
    }

    /** Without a password, validate cannot tell IAM authentication from a password variable that is not set on this machine. */
    @Test
    void validateKnowsTheSignInModeOfACloudSqlConnectionOnlyWhenItHasAPassword()
    {
        TestImagesConfiguration configuration = new TestImagesConfiguration(List.of(
            new TestImagesConfiguration.CloudSql("unknown", "mysql", "p:r:i", "reader", null, null, null, null, null, TestImagesConfiguration.Timeouts.DEFAULTS),
            new TestImagesConfiguration.CloudSql("builtIn", "mysql", "p:r:i", "reader", null, null, null, null, null, TestImagesConfiguration.Timeouts.DEFAULTS)),
            List.of());

        assertThat(TestImageWorkActionAccess.withSignInModes(configuration, Set.of("builtIn")).connections())
            .extracting(connection -> ((TestImagesConfiguration.CloudSql) connection).iamAuthentication())
            .containsExactly(null, false);
    }

    @Test
    void aConnectionWithBothKindsFailsInTheLineOfTheSecondBlock()
    {
        DatabaseTestImagesExtension extension = extension(project());

        assertThatThrownBy(() -> extension.connections(connections -> connections.mysql("production", connection -> {
            connection.jdbc(jdbc -> { });
            connection.cloudSql(cloudSql -> { });
        })))
            .isInstanceOf(GradleException.class)
            .hasMessage("databaseTestImages { connections { production } } configures both jdbc { } and cloudSql { }; keep one of them.");
    }

    @Test
    void anImageNameThatCannotBeATaskNameFails()
    {
        DatabaseTestImagesExtension extension = extension(project());

        assertThatThrownBy(() -> extension.getImages().create("shop-sk"))
            .isInstanceOf(GradleException.class)
            .hasMessage("databaseTestImages { images { shop-sk } }: an image name must match [a-z][A-Za-z0-9]*, because the task names hold it.");
    }

    @Test
    void eachImageGetsItsTasksAndCheckRunsValidate()
    {
        Project project = project();
        extension(project).getImages().create("shopSk");

        assertThat(project.getTasks().getNames()).contains("buildShopSkTestImage", "validateShopSkTestImage", "archiveShopSkMigrations", "buildTestImages", "validateTestImages");
        assertThat(project.getTasks().getByName("check").getTaskDependencies().getDependencies(null)).extracting(task -> task.getName()).contains("validateTestImages");
        assertThat(project.getTasks().getByName("validateTestImages").getTaskDependencies().getDependencies(null)).extracting(task -> task.getName())
            .containsExactly("validateShopSkTestImage");
    }

    private Project project()
    {
        Project project = ProjectBuilder.builder().withProjectDir(dir).build();
        project.getPluginManager().apply(DatabaseTestImagePlugin.class);
        return project;
    }

    private static DatabaseTestImagesExtension extension(Project project)
    {
        return project.getExtensions().getByType(DatabaseTestImagesExtension.class);
    }
}
