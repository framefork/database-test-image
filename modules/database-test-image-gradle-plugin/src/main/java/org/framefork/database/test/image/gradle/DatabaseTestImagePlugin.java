package org.framefork.database.test.image.gradle;

import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.framefork.database.test.image.TestImagesConfiguration;
import org.framefork.database.test.image.gradle.internal.ManifestSystemProperty;
import org.framefork.database.test.image.gradle.internal.TestImageLock;
import org.framefork.database.test.image.manifest.DatabaseTestImageManifest;
import org.gradle.api.GradleException;
import org.gradle.api.NamedDomainObjectProvider;
import org.gradle.api.Plugin;
import org.gradle.api.Project;
import org.gradle.api.Task;
import org.gradle.api.artifacts.Configuration;
import org.gradle.api.artifacts.DependencyScopeConfiguration;
import org.gradle.api.artifacts.DependencySet;
import org.gradle.api.artifacts.ExternalModuleDependency;
import org.gradle.api.artifacts.ResolvableConfiguration;
import org.gradle.api.artifacts.dsl.DependencyFactory;
import org.gradle.api.attributes.Bundling;
import org.gradle.api.attributes.Category;
import org.gradle.api.attributes.LibraryElements;
import org.gradle.api.attributes.Usage;
import org.gradle.api.attributes.java.TargetJvmEnvironment;
import org.gradle.api.model.ObjectFactory;
import org.gradle.api.provider.MapProperty;
import org.gradle.api.provider.Provider;
import org.gradle.api.provider.ProviderFactory;
import org.gradle.api.provider.SetProperty;
import org.gradle.api.services.BuildServiceSpec;
import org.gradle.api.tasks.Delete;
import org.gradle.api.tasks.TaskCollection;
import org.gradle.api.tasks.TaskProvider;
import org.gradle.api.tasks.testing.Test;
import org.gradle.language.base.plugins.LifecycleBasePlugin;

/**
 * The {@code org.framefork.database-test-image} plugin: the {@code databaseTestImages { }} extension, three tasks per image, the aggregates
 * {@value #BUILD_ALL_TASK} and {@value #VALIDATE_ALL_TASK}, the configurations of the worker class paths, and on every {@code Test} task of the project the
 * system property {@code database-test-image.manifest.<image>} of each image.
 *
 * <p>The plugin jar holds no driver. The tasks run the module in an isolated class loader of {@value #BUILD_CLASSPATH}, which holds the module, both JDBC
 * drivers and, when a connection uses Cloud SQL, its connector, or of {@value #VALIDATE_CLASSPATH}, which holds the module only, so {@code check} downloads
 * no driver.
 */
public abstract class DatabaseTestImagePlugin implements Plugin<Project>
{

    /** The consumer's configuration for anything the workers need besides the defaults, such as a platform that pins the drivers. */
    public static final String TOOLING = "databaseTestImageTooling";

    /** The worker class path of the build and archive tasks. */
    public static final String BUILD_CLASSPATH = "databaseTestImageBuildClasspath";

    /** The worker class path of the validate tasks. */
    public static final String VALIDATE_CLASSPATH = "databaseTestImageValidateClasspath";

    public static final String BUILD_ALL_TASK = "buildTestImages";
    public static final String VALIDATE_ALL_TASK = "validateTestImages";

    static final String GROUP = "database test images";

    private static final String VALIDATE_DEPENDENCIES = "databaseTestImageValidateDependencies";
    private static final String BUILD_DEPENDENCIES = "databaseTestImageBuildDependencies";

    private static final Pattern IMAGE_NAME = Pattern.compile("[a-z][A-Za-z0-9]*");

    @Override
    public void apply(Project project)
    {
        project.getPluginManager().apply(LifecycleBasePlugin.class);
        PluginProperties versions = PluginProperties.load();
        DatabaseTestImagesExtension extension = project.getExtensions().create(DatabaseTestImagesExtension.NAME, DatabaseTestImagesExtension.class);
        Classpaths classpaths = configureClasspaths(project, extension, versions);
        Provider<TestImageLock> lock = project.getGradle().getSharedServices()
            .registerIfAbsent(TestImageLock.NAME, TestImageLock.class, (BuildServiceSpec<?> spec) -> spec.getMaxParallelUsages().set(1));
        ProviderFactory providers = project.getProviders();
        ObjectFactory objects = project.getObjects();

        // Each password stays a provider of its own, read when a task runs, so it is in no configuration cache entry. A map property with one absent value
        // is absent as a whole, so an absent password adds an empty map.
        MapProperty<String, String> passwords = objects.mapProperty(String.class, String.class);
        SetProperty<String> connectionsWithPassword = objects.setProperty(String.class);
        extension.getConnections().getAll().all(connection -> {
            String name = connection.getName();
            Provider<String> password = connection.getJdbc().getPassword().orElse(connection.getCloudSql().getPassword());
            passwords.putAll(password.map(value -> Map.of(name, value)).orElse(Map.of()));
            connectionsWithPassword.addAll(password.map(value -> Set.of(name)).orElse(Set.of()));
        });
        Provider<Map<String, String>> environment = providers.environmentVariablesPrefixedBy("");
        Provider<TestImagesConfiguration> offlineConfiguration = providers.provider(() -> ConfigurationMapping.map(extension, Set.of()));

        TaskProvider<BuildTestImages> buildAll = project.getTasks().register(BUILD_ALL_TASK, BuildTestImages.class, task -> {
            task.setGroup(GROUP);
            task.setDescription("Builds every database test image of the project.");
            task.dependsOn(project.getTasks().withType(BuildTestImage.class));
        });
        TaskProvider<Task> validateAll = project.getTasks().register(VALIDATE_ALL_TASK, task -> {
            task.setGroup(LifecycleBasePlugin.VERIFICATION_GROUP);
            task.setDescription("Checks every database test image of the project without production and without Docker.");
            task.dependsOn(project.getTasks().withType(ValidateTestImage.class));
        });
        project.getTasks().named(LifecycleBasePlugin.CHECK_TASK_NAME).configure(check -> check.dependsOn(validateAll));

        extension.getImages().all(image -> {
            String name = image.getName();
            if (!IMAGE_NAME.matcher(name).matches()) {
                throw new GradleException("databaseTestImages { images { " + name + " } }: an image name must match [a-z][A-Za-z0-9]*, because the task names hold it.");
            }
            String capitalized = capitalize(name);
            Provider<TestImagesConfiguration> runConfiguration = providers.provider(() -> ConfigurationMapping.map(extension, ConfigurationMapping.connectionsOf(image)));

            project.getTasks().register("validate" + capitalized + "TestImage", ValidateTestImage.class, task -> {
                task.setGroup(LifecycleBasePlugin.VERIFICATION_GROUP);
                task.setDescription("Checks the database test image " + name + " without production and without Docker.");
                task.getImageName().set(name);
                task.getConfiguration().set(offlineConfiguration);
                task.getWorkerClasspath().from(classpaths.validate());
                task.getConnectionsWithPassword().set(connectionsWithPassword);
                task.getBuildCommand().set("build" + capitalized + "TestImage (or " + BUILD_ALL_TASK + ")");
            });
            project.getTasks().register("build" + capitalized + "TestImage", BuildTestImage.class, task -> {
                task.setGroup(GROUP);
                task.setDescription("Builds the database test image " + name + " from production, writes its tag into the references and archives the applied migrations.");
                task.getImageName().set(name);
                task.getConfiguration().set(runConfiguration);
                task.getWorkerClasspath().from(classpaths.build());
                task.getPush().convention(buildAll.flatMap(BuildTestImages::getPush));
                task.getPasswords().set(passwords);
                task.getDockerEnvironment().set(environment);
                task.getWorkingDirectory().set(image.getWorkingDirectory());
                task.getReferenceFiles().from(providers.provider(() -> image.getReferences().references().stream().map(ReferencesSpec.Reference::file).toList()));
                task.getLock().set(lock);
                task.usesService(lock);
            });
            project.getTasks().register("archive" + capitalized + "Migrations", ArchiveMigrations.class, task -> {
                task.setGroup(GROUP);
                task.setDescription("Moves the migrations of the database test image " + name + " that every production history has applied into the archive folders.");
                task.getImageName().set(name);
                task.getConfiguration().set(runConfiguration);
                task.getWorkerClasspath().from(classpaths.build());
                task.getPasswords().set(passwords);
                task.getLock().set(lock);
                task.usesService(lock);
            });

            ManifestSystemProperty manifestProperty = objects.newInstance(ManifestSystemProperty.class);
            manifestProperty.getImageName().set(name);
            manifestProperty.getManifest().set(image.getWorkingDirectory().file(DatabaseTestImageManifest.FILE_NAME));
            project.getTasks().withType(Test.class).configureEach(test -> test.getJvmArgumentProviders().add(manifestProperty));
        });

        orderReaders(project);
    }

    /** The image name as the task names hold it: {@code shop} is in {@code buildShopTestImage}. */
    static String capitalize(String imageName)
    {
        return imageName.substring(0, 1).toUpperCase(Locale.ROOT) + imageName.substring(1);
    }

    /**
     * A build writes reference files, which are often test sources, and an archive run moves migrations, which are often resources. Any task of this project
     * can read them, a compiler as well as Javadoc or a linter, so every task runs after the builds and archive runs that are in the same Gradle build. A
     * delete task is left out, so a {@code clean} named before them still runs first. A reader in another project is not covered, and a task that a build or an archive
     * run depends on makes a cycle, which Gradle reports.
     */
    private static void orderReaders(Project project)
    {
        TaskCollection<BuildTestImage> builds = project.getTasks().withType(BuildTestImage.class);
        TaskCollection<ArchiveMigrations> archives = project.getTasks().withType(ArchiveMigrations.class);
        project.getTasks().configureEach(task -> {
            if (!(task instanceof BuildTestImage || task instanceof ArchiveMigrations || task instanceof BuildTestImages || task instanceof Delete)) {
                task.mustRunAfter(builds, archives);
            }
        });
    }

    private record Classpaths(NamedDomainObjectProvider<ResolvableConfiguration> validate, NamedDomainObjectProvider<ResolvableConfiguration> build)
    {
    }

    /**
     * The consumer's {@value #TOOLING}, two internal dependency scopes holding the defaults, and the two resolvable worker class paths. The defaults are added
     * when a class path resolves, so they follow the extension as configured. The drivers are added at a preferred version only, so a platform in
     * {@value #TOOLING} overrides them.
     */
    private static Classpaths configureClasspaths(Project project, DatabaseTestImagesExtension extension, PluginProperties versions)
    {
        DependencyFactory dependencyFactory = project.getDependencyFactory();
        NamedDomainObjectProvider<DependencyScopeConfiguration> tooling = project.getConfigurations().dependencyScope(TOOLING, configuration ->
            configuration.setDescription("Anything the database test image workers need besides the defaults, such as a platform that pins the JDBC drivers."));
        NamedDomainObjectProvider<DependencyScopeConfiguration> validateDependencies = project.getConfigurations().dependencyScope(VALIDATE_DEPENDENCIES, configuration -> {
            configuration.setDescription("The default dependencies of " + VALIDATE_CLASSPATH + ".");
            configuration.extendsFrom(tooling.get());
            configuration.withDependencies(dependencies -> dependencies.add(dependencyFactory.create("org.framefork", "database-test-image", versions.version())));
        });
        NamedDomainObjectProvider<DependencyScopeConfiguration> buildDependencies = project.getConfigurations().dependencyScope(BUILD_DEPENDENCIES, configuration -> {
            configuration.setDescription("The default dependencies of " + BUILD_CLASSPATH + ".");
            configuration.extendsFrom(validateDependencies.get());
            configuration.withDependencies(dependencies -> addDrivers(dependencies, dependencyFactory, extension, versions));
        });
        ObjectFactory objects = project.getObjects();
        NamedDomainObjectProvider<ResolvableConfiguration> validate = project.getConfigurations().resolvable(VALIDATE_CLASSPATH, configuration -> {
            configuration.setDescription("The worker class path of the validate tasks.");
            configuration.extendsFrom(validateDependencies.get());
            configureWorkerClasspath(configuration, objects);
        });
        NamedDomainObjectProvider<ResolvableConfiguration> build = project.getConfigurations().resolvable(BUILD_CLASSPATH, configuration -> {
            configuration.setDescription("The worker class path of the build and archive tasks.");
            configuration.extendsFrom(buildDependencies.get());
            configureWorkerClasspath(configuration, objects);
        });
        return new Classpaths(validate, build);
    }

    /** Both drivers always, because a JDBC URL is often unknown until the task runs; the Cloud SQL connector of each engine that a Cloud SQL connection uses. */
    private static void addDrivers(DependencySet dependencies, DependencyFactory dependencyFactory, DatabaseTestImagesExtension extension, PluginProperties versions)
    {
        addPreferred(dependencies, dependencyFactory, "com.mysql:mysql-connector-j:" + versions.mysqlConnectorVersion());
        addPreferred(dependencies, dependencyFactory, "org.postgresql:postgresql:" + versions.postgresqlVersion());
        boolean mysql = false;
        boolean postgres = false;
        for (ConnectionSpec connection : extension.getConnections().getAll()) {
            if (connection.cloudSqlConfigured()) {
                mysql |= connection.getEngine().get().equals("mysql");
                postgres |= connection.getEngine().get().equals("postgres");
            }
        }
        if (mysql) {
            addPreferred(dependencies, dependencyFactory, "com.google.cloud.sql:mysql-socket-factory-connector-j-8:" + versions.cloudSqlConnectorVersion());
        }
        if (postgres) {
            addPreferred(dependencies, dependencyFactory, "com.google.cloud.sql:postgres-socket-factory:" + versions.cloudSqlConnectorVersion());
        }
    }

    /** Adds {@code group:name:version} with the version only preferred, so any other requirement, such as a platform's, wins. */
    private static void addPreferred(DependencySet dependencies, DependencyFactory dependencyFactory, String notation)
    {
        String[] parts = notation.split(":", 3);
        ExternalModuleDependency dependency = dependencyFactory.create(parts[0], parts[1], null);
        dependency.version(constraint -> constraint.prefer(parts[2]));
        dependencies.add(dependency);
    }

    private static void configureWorkerClasspath(Configuration configuration, ObjectFactory objects)
    {
        configuration.attributes(attributes -> {
            attributes.attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage.class, Usage.JAVA_RUNTIME));
            attributes.attribute(Category.CATEGORY_ATTRIBUTE, objects.named(Category.class, Category.LIBRARY));
            attributes.attribute(LibraryElements.LIBRARY_ELEMENTS_ATTRIBUTE, objects.named(LibraryElements.class, LibraryElements.JAR));
            attributes.attribute(Bundling.BUNDLING_ATTRIBUTE, objects.named(Bundling.class, Bundling.EXTERNAL));
            // Guava, which the Cloud SQL connector brings, publishes an Android and a JRE variant.
            attributes.attribute(TargetJvmEnvironment.TARGET_JVM_ENVIRONMENT_ATTRIBUTE, objects.named(TargetJvmEnvironment.class, TargetJvmEnvironment.STANDARD_JVM));
        });
    }
}
