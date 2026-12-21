package org.framefork.database.test.image.internal.flow;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;
import org.framefork.database.test.image.TestImageException;
import org.framefork.database.test.image.TestImagesConfiguration;
import org.framefork.database.test.image.internal.archive.ArchiveExecutor;
import org.framefork.database.test.image.internal.archive.ArchivePlan;
import org.framefork.database.test.image.internal.archive.ArchivePlanner;
import org.framefork.database.test.image.internal.archive.HistoryReader;
import org.framefork.database.test.image.internal.archive.HistoryRow;
import org.framefork.database.test.image.internal.connection.ConnectionException;
import org.framefork.database.test.image.internal.connection.ConnectionSpec;
import org.framefork.database.test.image.internal.connection.Connections;
import org.framefork.database.test.image.internal.connection.IamIdentity;
import org.framefork.database.test.image.internal.connection.IamUsers;
import org.framefork.database.test.image.internal.connection.Secret;
import org.framefork.database.test.image.internal.data.DataRowsGenerator;
import org.framefork.database.test.image.internal.data.DataSelection;
import org.framefork.database.test.image.internal.image.ContentHash;
import org.framefork.database.test.image.internal.image.DockerCli;
import org.framefork.database.test.image.internal.image.GeneratedScripts;
import org.framefork.database.test.image.internal.image.ImageBuildStrategy;
import org.framefork.database.test.image.internal.image.ImageManifest;
import org.framefork.database.test.image.internal.image.ImageReuse;
import org.framefork.database.test.image.internal.image.WorkingDirectory;
import org.framefork.database.test.image.internal.reference.TagReference;
import org.framefork.database.test.image.internal.reference.TagReferences;
import org.framefork.database.test.image.internal.schema.BuildLog;
import org.framefork.database.test.image.internal.schema.SchemaScriptGenerator;
import org.framefork.database.test.image.internal.schema.SchemaScripts;
import org.jspecify.annotations.Nullable;

/**
 * The three operations over one checked image.
 *
 * <p>A build runs the stages in this order, so a failure leaves the reference files and the migrations untouched: the offline checks, which include every
 * reference; the production histories and the archive plan, which checks every checksum; the schema and the rows; the working directory and the content
 * hash; the image, built or reused; the references; the archive moves. The production connections are closed before Docker runs.
 */
public final class TestImageFlow
{

    private TestImageFlow()
    {
    }

    /**
     * What a run needs besides the image.
     *
     * @param passwords by connection name
     * @param pushBuilder the buildx builder of a pushed build, or null for the library's own {@code docker-container} builder. The public API passes null;
     *     tests that may not start a privileged container pass {@code default}
     * @param output receives the lines {@code docker} prints
     * @param iamIdentity finds the Google account of a Cloud SQL connection with IAM authentication and no user name
     */
    public record Context(Map<String, String> passwords, ClassLoader driverClassLoader, DockerCli docker, @Nullable String pushBuilder, Instant now, BuildLog log,
        Consumer<String> output, IamIdentity iamIdentity)
    {

        public Context
        {
            passwords = Map.copyOf(passwords);
        }

        @Override
        public String toString()
        {
            return "Context[now=" + now + "]";
        }
    }

    /**
     * @param tag the tag the references now hold
     * @param reused whether an image with the same content existed
     * @param updatedReferences the reference files whose content changed
     */
    public record Outcome(String repository, String tag, boolean reused, List<Path> updatedReferences, List<ArchivePlan.Move> moves)
    {

        public Outcome
        {
            updatedReferences = List.copyOf(updatedReferences);
            moves = List.copyOf(moves);
        }
    }

    /**
     * The offline checks, and the comparison of the working directory with a fresh render. Opens no connection and runs no program.
     *
     * @return one line per problem; the warnings go to the log, and so does one line that confirms a valid image
     */
    public static List<String> validate(TestImagesConfiguration configuration, String image, String buildCommand, BuildLog log)
    {
        ConfigurationCheck.Result result = ConfigurationCheck.check(configuration, image, null);
        result.warnings().forEach(log::warn);
        ConfigurationCheck.CheckedImage checked = result.image();
        if (checked == null) {
            return result.problems();
        }
        List<String> problems = new ArrayList<>(WorkingDirectory.differences(checked.workingDirectory(), checked.spec(), buildCommand));
        Set<String> tags = referencedTags(checked.references());
        if (WorkingDirectory.holdsBuild(checked.workingDirectory())) {
            problems.addAll(manifest(configuration, checked).differences(checked.workingDirectory(), tags, buildCommand));
        }
        if (problems.isEmpty()) {
            log.info("Test image " + checked.name() + ": configuration and working directory are up to date" + describe(tags)
                + WorkingDirectory.writtenByAnotherVersion(checked.workingDirectory())
                .map(version -> "; database-test-image " + version + " wrote its generated files, and this version bakes the same image, so the next build rewrites them")
                .orElse(""));
        }
        return problems;
    }

    /** What the manifest of the image holds but the tag, from the configuration, which the checks have accepted. */
    public static ImageManifest manifest(TestImagesConfiguration configuration, ConfigurationCheck.CheckedImage checked)
    {
        TestImagesConfiguration.Image image = configuration.images().stream()
            .filter(candidate -> candidate.name().equals(checked.name()))
            .findFirst()
            .orElseThrow();
        List<ImageManifest.Database> databases = image.databases().stream()
            .map(database -> new ImageManifest.Database(database.name(), Objects.requireNonNullElse(database.schemaName(), database.name()),
                database.data().stream().filter(table -> !table.migrationHistory()).map(TestImagesConfiguration.DataTable::name).toList(),
                database.data().stream().filter(TestImagesConfiguration.DataTable::migrationHistory).map(TestImagesConfiguration.DataTable::name).toList()))
            .toList();
        return new ImageManifest(checked.engine(), checked.repository().name(), checked.spec().credentials(), databases);
    }

    /** The tags that the references hold now, in the order of the references. */
    private static Set<String> referencedTags(List<TagReference> references)
    {
        Set<String> tags = new LinkedHashSet<>();
        for (TagReference reference : references) {
            String tag = TagReferences.current(reference);
            if (tag != null) {
                tags.add(tag);
            }
        }
        return tags;
    }

    /** The tag, as the end of a sentence, or nothing when the image has no references. A valid image has one tag: the manifest's. */
    private static String describe(Set<String> tags)
    {
        return tags.isEmpty() ? "" : " (tag " + String.join(", ", tags) + ")";
    }

    /** @throws TestImageException with the problems of the configuration */
    public static Outcome build(TestImagesConfiguration configuration, String image, boolean push, Context context) throws InterruptedException
    {
        ConfigurationCheck.CheckedImage checked = checked(configuration, image, context);
        context.log().info("Engine: " + checked.engine().displayName());

        Set<String> schemaConnections = new LinkedHashSet<>();
        checked.data().forEach(selection -> schemaConnections.add(selection.database().connection()));
        Set<String> names = new LinkedHashSet<>(schemaConnections);
        checked.histories().values().forEach(history -> names.add(history.connection()));

        ArchivePlan archive;
        GeneratedScripts scripts;
        Map<String, Connection> connections = open(checked, names, context);
        try {
            archive = planArchive(checked, connections, context);
            Map<String, HistoryReader.@Nullable Mark> historiesBefore = historyMarks(checked, connections);
            checkpoint("reading the schema");
            SchemaScripts schema = SchemaScriptGenerator.generate(checked.schema(), connections, context.log());
            checkpoint("reading the rows");
            List<DataSelection> data = checked.data();
            String rows = DataRowsGenerator.generate(checked.engine(), data, schema, connections, context.log());
            checkUnmigrated(historiesBefore, historyMarks(checked, connections));
            scripts = new GeneratedScripts(schema.schema(), rows, schema.triggers());
        } finally {
            close(connections);
        }

        checkpoint("writing the working directory");
        WorkingDirectory.write(checked.workingDirectory(), checked.spec(), scripts);
        String hash = ContentHash.of(checked.workingDirectory(), checked.spec());
        checkpoint("building the image");
        ImageBuildStrategy strategy = ImageBuildStrategy.select(push, context.pushBuilder());
        Optional<String> existing = ImageReuse.existingTag(strategy.pushes(), checked.repository(), hash, context.docker(), context.log());
        String tag = existing.orElse(ContentHash.tag(context.now(), hash));
        String name = checked.repository().name() + ":" + tag;
        if (existing.isEmpty()) {
            strategy.build(context.docker(), checked.workingDirectory(), name, checked.spec().platforms(), context.output());
        }
        context.log().info("Image: " + name);
        manifest(configuration, checked).write(checked.workingDirectory(), tag);

        checkpoint("writing the references");
        List<Path> updated = TagReferences.write(checked.references(), tag);
        updated.forEach(file -> context.log().info("Updated " + file));
        moveAfterReferences(archive, name, context);
        return new Outcome(checked.repository().name(), tag, existing.isPresent(), updated, archive.moves());
    }

    /**
     * Moves the migrations of a build whose image exists and whose references hold its tag. Neither is undone when the moves fail or are cancelled, so the
     * failure says so.
     */
    private static void moveAfterReferences(ArchivePlan archive, String image, Context context) throws InterruptedException
    {
        String state = "The image " + image + " exists and the references hold its tag";
        if (Thread.interrupted()) {
            throw new InterruptedException(state + "; the run was cancelled before it moved any migration");
        }
        try {
            ArchiveExecutor.execute(archive, context.log()::info);
        } catch (InterruptedException e) {
            InterruptedException cancelled = new InterruptedException(state + "; the run was cancelled, and only the archive moves were undone");
            cancelled.initCause(e);
            throw cancelled;
        } catch (RuntimeException e) {
            List<String> problems = new ArrayList<>();
            problems.add(state + "; moving the migrations failed:");
            problems.addAll(Objects.requireNonNullElse(e.getMessage(), e.toString()).lines().toList());
            throw new TestImageException(problems, e);
        }
    }

    /**
     * Reads the histories, plans and moves; builds nothing.
     *
     * @throws TestImageException when the image has no archive rules, or with the problems of the configuration
     */
    public static List<ArchivePlan.Move> archive(TestImagesConfiguration configuration, String image, Context context) throws InterruptedException
    {
        ConfigurationCheck.CheckedImage checked = checked(configuration, image, context);
        if (checked.archiveRules().isEmpty()) {
            throw new TestImageException(List.of("The image " + image + " has no archive rules"));
        }
        Set<String> names = new LinkedHashSet<>();
        checked.histories().values().forEach(history -> names.add(history.connection()));
        ArchivePlan archive;
        Map<String, Connection> connections = open(checked, names, context);
        try {
            archive = planArchive(checked, connections, context);
        } finally {
            close(connections);
        }
        checkpoint("moving the migrations");
        ArchiveExecutor.execute(archive, context.log()::info);
        return archive.moves();
    }

    private static ConfigurationCheck.CheckedImage checked(TestImagesConfiguration configuration, String image, Context context)
    {
        ConfigurationCheck.Result result = ConfigurationCheck.check(configuration, image, context.passwords().keySet());
        result.warnings().forEach(context.log()::warn);
        ConfigurationCheck.CheckedImage checked = result.image();
        if (checked == null) {
            throw new TestImageException(result.problems());
        }
        return checked;
    }

    /** Reads every history the rules check, so the plan sees production before the image's own history is copied, and plans the moves. */
    private static ArchivePlan planArchive(ConfigurationCheck.CheckedImage checked, Map<String, Connection> connections, Context context) throws InterruptedException
    {
        if (checked.archiveRules().isEmpty()) {
            return new ArchivePlan(List.of());
        }
        checkpoint("reading the migration histories");
        Map<String, List<HistoryRow>> histories = new LinkedHashMap<>();
        for (ConfigurationCheck.HistorySource history : checked.histories().values()) {
            Connection connection = connections.get(history.connection());
            if (connection == null) {
                throw new IllegalStateException("The connection " + history.connection() + " is not open");
            }
            histories.put(history.key(), HistoryReader.read(connection, checked.engine(), history.schema(), history.table(), history.key()));
        }
        return ArchivePlanner.plan(checked.archiveRules(), histories, context.now(), context.log()::info);
    }

    /**
     * How far each history of the image is. The schema and the rows are read one after the other, outside a transaction, so a deploy in between gives an
     * image whose history holds a migration that its schema lacks.
     */
    private static Map<String, HistoryReader.@Nullable Mark> historyMarks(ConfigurationCheck.CheckedImage checked, Map<String, Connection> connections)
    {
        Map<String, HistoryReader.@Nullable Mark> marks = new LinkedHashMap<>();
        for (DataSelection selection : checked.data()) {
            Connection connection = connections.get(selection.database().connection());
            if (connection == null) {
                throw new IllegalStateException("The connection " + selection.database().connection() + " is not open");
            }
            for (String table : selection.database().historyTables()) {
                marks.put(selection.database().ref() + "." + table, HistoryReader.mark(connection, checked.engine(), selection.database().schemaName(), table));
            }
        }
        return marks;
    }

    private static void checkUnmigrated(Map<String, HistoryReader.@Nullable Mark> before, Map<String, HistoryReader.@Nullable Mark> after)
    {
        List<String> changed = before.keySet().stream().filter(ref -> !Objects.equals(before.get(ref), after.get(ref))).toList();
        if (!changed.isEmpty()) {
            throw new TestImageException(List.of("Production migrated during the build: the history " + String.join(", ", changed)
                + " changed while the schema and the rows were read; run the build again"));
        }
    }

    /** Opens the connections with their passwords; closes those already open when one fails. */
    private static Map<String, Connection> open(ConfigurationCheck.CheckedImage checked, Set<String> names, Context context) throws InterruptedException
    {
        Map<String, Connection> connections = new LinkedHashMap<>();
        try {
            for (String name : names) {
                checkpoint("connecting to " + name);
                ConnectionSpec spec = checked.connections().get(name);
                if (spec == null) {
                    throw new IllegalStateException("The connection " + name + " was not checked");
                }
                ConnectionSpec withPassword = withPassword(spec, context.passwords().get(name));
                if (withPassword instanceof ConnectionSpec.CloudSql cloudSql) {
                    withPassword = IamUsers.withUser(cloudSql, context.iamIdentity(), context.log()::info);
                }
                ClassLoader previous = Thread.currentThread().getContextClassLoader();
                // The Cloud SQL connector loads its socket factory through the context class loader.
                Thread.currentThread().setContextClassLoader(context.driverClassLoader());
                try {
                    connections.put(name, Connections.open(withPassword, context.driverClassLoader()));
                } finally {
                    Thread.currentThread().setContextClassLoader(previous);
                }
            }
        } catch (RuntimeException | InterruptedException e) {
            close(connections);
            throw e;
        }
        return connections;
    }

    private static ConnectionSpec withPassword(ConnectionSpec spec, @Nullable String password)
    {
        Secret secret = password == null ? null : new Secret(password);
        return switch (spec) {
            case ConnectionSpec.Jdbc jdbc -> new ConnectionSpec.Jdbc(jdbc.name(), jdbc.engine(), jdbc.url(), jdbc.username(), secret, jdbc.timeouts());
            case ConnectionSpec.CloudSql cloudSql -> {
                if (cloudSql.iamAuthentication() && secret != null) {
                    throw new ConnectionException("Connection " + cloudSql.name() + ": a password was given, but the connection signs in with IAM authentication;"
                        + " turn IAM authentication off, or give no password");
                }
                if (!cloudSql.iamAuthentication() && secret == null) {
                    throw new ConnectionException("Connection " + cloudSql.name() + ": the connection signs in with a password, but none was given");
                }
                yield new ConnectionSpec.CloudSql(cloudSql.name(), cloudSql.engine(), cloudSql.instance(), cloudSql.username(), cloudSql.ipType(),
                    cloudSql.credentialsFile(), cloudSql.impersonateServiceAccount(), secret, cloudSql.database(), cloudSql.timeouts());
            }
        };
    }

    private static void close(Map<String, Connection> connections)
    {
        for (Connection connection : connections.values()) {
            try {
                connection.close();
            } catch (SQLException e) {
                // A read-only session holds nothing to keep; the server drops it.
            }
        }
    }

    /** Stops between stages when the thread was interrupted, as a build tool does on a cancel. */
    private static void checkpoint(String next) throws InterruptedException
    {
        if (Thread.interrupted()) {
            throw new InterruptedException("The run was cancelled before " + next);
        }
    }
}
