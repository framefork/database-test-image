package org.framefork.database.test.image.gradle;

import java.io.File;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.framefork.database.test.image.TestImagesConfiguration;
import org.gradle.api.GradleException;
import org.gradle.api.Named;
import org.gradle.api.file.RegularFile;
import org.gradle.api.provider.Provider;
import org.jspecify.annotations.Nullable;

/**
 * Maps the extension to the module's {@link TestImagesConfiguration}, without passwords.
 *
 * <p>The URL, the user and the Cloud SQL instance of a connection often come from environment variables that only a machine with production access sets.
 * So only the connections in {@code required} must have them; any other connection gets placeholders that pass the offline checks. {@code validate} requires
 * none, and a build or an archive run requires those of its own image.
 *
 * <p>Whether a Cloud SQL connection uses IAM authentication depends on whether it has a password, which the plugin reads only when the task runs. The
 * mapping leaves the sign-in mode unknown. A build or an archive run then decides it by the passwords; {@code validate} learns which connections have one,
 * see {@code internal.TestImageWorkAction}.
 */
final class ConfigurationMapping
{

    static final String UNKNOWN_USER = "unknown";

    private final Set<String> required;

    private ConfigurationMapping(Set<String> required)
    {
        this.required = required;
    }

    static TestImagesConfiguration map(DatabaseTestImagesExtension extension, Set<String> requiredConnections)
    {
        return new ConfigurationMapping(requiredConnections).configuration(extension);
    }

    /** The connections an image reads: those of its databases and of its archive rules. */
    static Set<String> connectionsOf(ImageSpec image)
    {
        Set<String> names = new LinkedHashSet<>();
        image.getDatabases().forEach(database -> {
            String connection = database.getConnection().getOrNull();
            if (connection != null) {
                names.add(connection);
            }
        });
        image.getArchive().rules().forEach(rule -> rule.appliedOn().forEach(appliedOn -> names.add(appliedOn.connection())));
        return names;
    }

    private TestImagesConfiguration configuration(DatabaseTestImagesExtension extension)
    {
        List<TestImagesConfiguration.Connection> connections = sorted(extension.getConnections().getAll()).stream().map(this::connection).toList();
        List<TestImagesConfiguration.Image> images = sorted(extension.getImages()).stream().map(ConfigurationMapping::image).toList();
        return new TestImagesConfiguration(connections, images);
    }

    private TestImagesConfiguration.Connection connection(ConnectionSpec connection)
    {
        String name = connection.getName();
        String engine = connection.getEngine().get();
        String path = "connections { " + name;
        TestImagesConfiguration.Timeouts timeouts = new TestImagesConfiguration.Timeouts(
            required(connection.getStatementTimeout(), path + " { statementTimeout"),
            required(connection.getLockTimeout(), path + " { lockTimeout"),
            required(connection.getConnectTimeout(), path + " { connectTimeout"));
        boolean strict = required.contains(name);
        if (connection.jdbcConfigured()) {
            JdbcSpec jdbc = connection.getJdbc();
            String url = value(jdbc.getUrl(), strict, path + " { jdbc { url", engine.equals("postgres") ? "jdbc:postgresql://unknown.invalid/unknown" : "jdbc:mysql://unknown.invalid/");
            String username = value(jdbc.getUsername(), strict, path + " { jdbc { username", UNKNOWN_USER);
            return new TestImagesConfiguration.Jdbc(name, engine, url, username, timeouts);
        }
        if (connection.cloudSqlConfigured()) {
            CloudSqlSpec cloudSql = connection.getCloudSql();
            String instance = value(cloudSql.getInstance(), strict, path + " { cloudSql { instance", "unknown:unknown:unknown");
            // Optional: without it, IAM authentication takes the user name of the Google account when the task runs.
            return new TestImagesConfiguration.CloudSql(name, engine, instance, cloudSql.getUsername().getOrNull(), null, cloudSql.getIpType().getOrNull(),
                file(cloudSql.getCredentialsFile().getOrNull()), cloudSql.getImpersonateServiceAccount().getOrNull(), cloudSql.getDatabase().getOrNull(), timeouts);
        }
        throw new GradleException("databaseTestImages { connections { " + name + " } } has neither jdbc { } nor cloudSql { }; add one of them.");
    }

    private static TestImagesConfiguration.Image image(ImageSpec image)
    {
        String name = image.getName();
        String path = "images { " + name;
        List<TestImagesConfiguration.Database> databases = sorted(image.getDatabases()).stream().map(database -> database(path, database)).toList();
        ContainerSpec container = image.getImage();
        List<String> platforms = container.getPlatforms().getOrElse(List.of());
        TestImagesConfiguration.Container mappedContainer = new TestImagesConfiguration.Container(required(container.getRepository(), path + " { image { repository"),
            container.getBase().getOrNull(), file(container.getDockerfile().getOrNull()), platforms.isEmpty() ? null : platforms);
        CredentialsSpec credentials = image.getCredentials();
        TestImagesConfiguration.Credentials mappedCredentials = new TestImagesConfiguration.Credentials(
            required(credentials.getUser(), path + " { credentials { user"),
            required(credentials.getPassword(), path + " { credentials { password"),
            required(credentials.getDatabase(), path + " { credentials { database"),
            credentials.getRootPassword().getOrNull());
        File workingDirectory = required(image.getWorkingDirectory(), path + " { workingDirectory").getAsFile();
        List<TestImagesConfiguration.Reference> references = image.getReferences().references().stream()
            .<TestImagesConfiguration.Reference>map(reference -> reference.regex()
                ? new TestImagesConfiguration.RegexReference(reference.file(), reference.value())
                : new TestImagesConfiguration.ConstantReference(reference.file(), reference.value()))
            .toList();
        List<TestImagesConfiguration.ArchiveRule> rules = new ArrayList<>();
        int number = 0;
        for (ArchiveRuleSpec rule : image.getArchive().rules()) {
            number++;
            String rulePath = path + " { archive { rule " + number;
            ArchiveRuleSpec.History history = rule.history();
            rules.add(new TestImagesConfiguration.ArchiveRule(
                required(rule.getSource(), rulePath + " { source").getAsFile(),
                required(rule.getTarget(), rulePath + " { target").getAsFile(),
                required(rule.getOlderThan(), rulePath + " { olderThan"),
                history == null ? null : new TestImagesConfiguration.History(history.database(), history.table()),
                rule.appliedOn().stream().map(appliedOn -> new TestImagesConfiguration.AppliedOn(appliedOn.connection(), appliedOn.schema(), appliedOn.table())).toList()));
        }
        return new TestImagesConfiguration.Image(name, databases, List.copyOf(image.getBefore().getFiles()), List.copyOf(image.getAfter().getFiles()), mappedContainer,
            image.getBake().getOrNull(), image.getDefiners().getOrNull(), mappedCredentials, workingDirectory, references, rules);
    }

    private static TestImagesConfiguration.Database database(String imagePath, DatabaseSpec database)
    {
        String path = imagePath + " { databases { " + database.getName();
        SchemaSpec schema = database.getSchema();
        Set<String> kinds = schema.getKinds().getOrElse(Set.of());
        List<TestImagesConfiguration.DataTable> tables = sorted(database.getData().getTables()).stream()
            .map(table -> new TestImagesConfiguration.DataTable(table.getName(), table.getWhere().getOrNull(), table.getMaxRows().getOrNull(),
                table.getMigrationHistory().getOrElse(false)))
            .toList();
        return new TestImagesConfiguration.Database(database.getName(), required(database.getConnection(), path + " { connection"), database.getSchemaName().getOrNull(),
            schema.getIncludes().getOrElse(List.of()), schema.getExcludes().getOrElse(List.of()), kinds.isEmpty() ? null : kinds, tables);
    }

    private static String value(Provider<String> provider, boolean strict, String path, String placeholder)
    {
        String value = provider.getOrNull();
        if (value != null) {
            return value;
        }
        if (strict) {
            throw notSet(path);
        }
        return placeholder;
    }

    private static <T> T required(Provider<T> provider, String path)
    {
        T value = provider.getOrNull();
        if (value == null) {
            throw notSet(path);
        }
        return value;
    }

    private static GradleException notSet(String path)
    {
        long depth = path.chars().filter(c -> c == '{').count();
        return new GradleException("databaseTestImages { " + path + " " + "} ".repeat((int) depth) + "} is not set.");
    }

    private static @Nullable File file(@Nullable RegularFile file)
    {
        return file == null ? null : file.getAsFile();
    }

    private static <T extends Named> List<T> sorted(Iterable<T> items)
    {
        List<T> list = new ArrayList<>();
        items.forEach(list::add);
        list.sort(Comparator.comparing(Named::getName));
        return list;
    }
}
