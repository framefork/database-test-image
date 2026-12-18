package org.framefork.database.test.image.internal.flow;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.framefork.database.test.image.TestImagesConfiguration;
import org.framefork.database.test.image.internal.archive.ArchiveRule;
import org.framefork.database.test.image.internal.archive.OlderThan;
import org.framefork.database.test.image.internal.connection.ConnectionSpec;
import org.framefork.database.test.image.internal.connection.Connections;
import org.framefork.database.test.image.internal.connection.Engine;
import org.framefork.database.test.image.internal.connection.Secret;
import org.framefork.database.test.image.internal.connection.Timeouts;
import org.framefork.database.test.image.internal.data.DataRowsGenerator;
import org.framefork.database.test.image.internal.data.DataSelection;
import org.framefork.database.test.image.internal.data.DataTable;
import org.framefork.database.test.image.internal.image.BakeMode;
import org.framefork.database.test.image.internal.image.ImageCredentials;
import org.framefork.database.test.image.internal.image.ImageSpec;
import org.framefork.database.test.image.internal.image.WorkingDirectory;
import org.framefork.database.test.image.internal.reference.TagReference;
import org.framefork.database.test.image.internal.reference.TagReferences;
import org.framefork.database.test.image.internal.registry.ImageRepository;
import org.framefork.database.test.image.internal.schema.DatabaseSelection;
import org.framefork.database.test.image.internal.schema.Definers;
import org.framefork.database.test.image.internal.schema.SchemaScriptRequest;
import org.framefork.schema.dump.ObjectKind;
import org.jspecify.annotations.Nullable;

/**
 * The checks of one image that need no database and no Docker, and the mapping of the public configuration to the internal specs. Each problem is one line,
 * and the check reports as many as it can find in one run.
 *
 * <p>It reads the file system: inputs must exist, every reference must match exactly once, and an archive rule's folders must exist or be created by an
 * earlier rule. It never checks table patterns, which need the catalog of production.
 */
public final class ConfigurationCheck
{

    static final Pattern IMAGE_NAME = Pattern.compile("[a-z][A-Za-z0-9]*");

    static final List<String> DEFAULT_PLATFORMS = List.of("linux/amd64", "linux/arm64");

    private static final Pattern PLATFORM = Pattern.compile("[a-z0-9]+/[a-z0-9_]+(/[a-z0-9]+)?");

    /** Stands for a password in the offline check, which knows only whether a connection has one. */
    private static final Secret PASSWORD_PLACEHOLDER = new Secret("offline-check");

    private ConfigurationCheck()
    {
    }

    /**
     * @param image the checked image, or null when there are problems
     * @param warnings lines about settings that work but are probably not meant
     */
    public record Result(List<String> problems, List<String> warnings, @Nullable CheckedImage image)
    {

        public Result
        {
            problems = List.copyOf(problems);
            warnings = List.copyOf(warnings);
        }
    }

    /** A production history table: {@code <connection>.<schema>.<table>} is its key in messages and in the archive planner. */
    public record HistorySource(String connection, String schema, String table)
    {

        public String key()
        {
            return connection + "." + schema + "." + table;
        }
    }

    /**
     * An image whose configuration has no problems, in the internal specs.
     *
     * @param connections every connection the image reads, for the schema or for an archive rule, without passwords
     * @param histories every history the archive rules check, by key
     */
    public record CheckedImage(
        String name,
        Engine engine,
        Map<String, ConnectionSpec> connections,
        SchemaScriptRequest schema,
        List<DataSelection> data,
        ImageSpec spec,
        Path workingDirectory,
        ImageRepository repository,
        List<TagReference> references,
        List<ArchiveRule> archiveRules,
        Map<String, HistorySource> histories
    )
    {

        public CheckedImage
        {
            connections = Map.copyOf(connections);
            data = List.copyOf(data);
            references = List.copyOf(references);
            archiveRules = List.copyOf(archiveRules);
            histories = Map.copyOf(histories);
        }
    }

    /**
     * @param connectionsWithPassword the connections that have a password, which decides the sign-in mode of a Cloud SQL connection that does not state it;
     *     null in an offline check, which knows no passwords and then skips the checks that depend on that mode
     */
    public static Result check(TestImagesConfiguration configuration, String imageName, @Nullable Set<String> connectionsWithPassword)
    {
        return new Check(configuration, connectionsWithPassword).run(imageName);
    }

    /** The engine of a connection, or null for an unknown name. */
    static @Nullable Engine engine(String name)
    {
        return switch (name) {
            case "mysql" -> Engine.MYSQL;
            case "postgres" -> Engine.POSTGRESQL;
            default -> null;
        };
    }

    private static String message(RuntimeException e)
    {
        return Objects.requireNonNullElse(e.getMessage(), e.toString());
    }

    private static final class Check
    {

        private final TestImagesConfiguration configuration;

        private final @Nullable Set<String> connectionsWithPassword;

        private final List<String> problems = new ArrayList<>();

        private final List<String> warnings = new ArrayList<>();

        private final Map<String, TestImagesConfiguration.Connection> connectionsByName = new LinkedHashMap<>();

        Check(TestImagesConfiguration configuration, @Nullable Set<String> connectionsWithPassword)
        {
            this.configuration = configuration;
            this.connectionsWithPassword = connectionsWithPassword;
        }

        Result run(String imageName)
        {
            for (TestImagesConfiguration.Connection connection : configuration.connections()) {
                if (connectionsByName.putIfAbsent(connection.name(), connection) != null) {
                    problems.add("Two connections are named " + connection.name());
                }
            }
            Map<String, TestImagesConfiguration.Image> imagesByName = new LinkedHashMap<>();
            for (TestImagesConfiguration.Image image : configuration.images()) {
                if (imagesByName.putIfAbsent(image.name(), image) != null) {
                    problems.add("Two images are named " + image.name());
                }
            }
            TestImagesConfiguration.Image image = imagesByName.get(imageName);
            if (image == null) {
                return new Result(List.of("There is no image " + imageName + "; the images are " + imagesByName.keySet()), List.of(), null);
            }
            CheckedImage checked = image(image);
            return new Result(problems, warnings, problems.isEmpty() ? checked : null);
        }

        private @Nullable CheckedImage image(TestImagesConfiguration.Image image)
        {
            if (!IMAGE_NAME.matcher(image.name()).matches()) {
                problems.add("The image name " + image.name() + " does not match [a-z][A-Za-z0-9]*, which task names need");
            }
            Engine engine = imageEngine(image);
            Map<String, ConnectionSpec> connections = new LinkedHashMap<>();

            List<DataSelection> data = new ArrayList<>();
            List<DatabaseSelection> databases = new ArrayList<>();
            Set<String> databaseNames = new LinkedHashSet<>();
            Map<String, String> refs = new LinkedHashMap<>();
            for (TestImagesConfiguration.Database database : image.databases()) {
                if (!databaseNames.add(database.name())) {
                    problems.add("Two databases of the image are named " + database.name());
                }
                DataSelection selection = database(database, refs);
                if (selection != null) {
                    data.add(selection);
                    databases.add(selection.database());
                    addConnection(connections, database.connection(), engine);
                }
            }
            if (engine != null) {
                problems.addAll(DataRowsGenerator.configurationProblems(engine, data));
            }

            Path workingDirectory = absolute(image.workingDirectory(), "the working directory");
            ImageSpec spec = spec(image, engine);
            ImageRepository repository = null;
            try {
                repository = ImageRepository.parse(image.container().repository());
            } catch (IllegalArgumentException e) {
                problems.add(message(e));
            }
            Definers definers = definers(image, engine);

            List<TagReference> references = references(image);
            List<Path> archiveInputs = new ArrayList<>();
            Map<String, HistorySource> histories = new LinkedHashMap<>();
            List<ArchiveRule> archiveRules = archiveRules(image, engine, connections, histories, archiveInputs);

            if (workingDirectory != null) {
                if (spec != null) {
                    problems.addAll(WorkingDirectory.configurationProblems(workingDirectory, spec));
                }
                List<Path> otherInputs = new ArrayList<>(references.stream().map(TagReference::file).toList());
                otherInputs.addAll(archiveInputs);
                for (Path input : otherInputs) {
                    if (WorkingDirectory.realPath(input).startsWith(WorkingDirectory.realPath(workingDirectory))) {
                        problems.add("The input " + input + " is inside the working directory " + workingDirectory + ", which every build deletes; move it out");
                    }
                }
                otherImages(image, workingDirectory, references, otherInputs);
            }

            if (problems.isEmpty() && engine != null && spec != null && workingDirectory != null && repository != null && definers != null) {
                return new CheckedImage(image.name(), engine, connections, new SchemaScriptRequest(engine, databases, spec.credentials().user(), definers), data, spec,
                    workingDirectory, repository, references, archiveRules, histories);
            }
            return null;
        }

        /** The one engine of the connections of the image's databases, or null after a problem. */
        private @Nullable Engine imageEngine(TestImagesConfiguration.Image image)
        {
            if (image.databases().isEmpty()) {
                problems.add("The image " + image.name() + " has no databases");
                return null;
            }
            Map<String, String> engines = new LinkedHashMap<>();
            boolean known = true;
            for (TestImagesConfiguration.Database database : image.databases()) {
                TestImagesConfiguration.Connection connection = connectionsByName.get(database.connection());
                if (connection == null) {
                    problems.add("The database " + database.name() + " reads the connection " + database.connection() + ", which does not exist; the connections are "
                        + connectionsByName.keySet());
                    known = false;
                } else if (connectionEngine(connection) == null) {
                    known = false;
                } else {
                    engines.put(connection.name(), connection.engine());
                }
            }
            if (!known) {
                return null;
            }
            if (new TreeSet<>(engines.values()).size() > 1) {
                problems.add("The image " + image.name() + " reads connections of more than one engine: " + engines.entrySet().stream()
                    .map(entry -> entry.getKey() + " (" + entry.getValue() + ")").collect(Collectors.joining(", ")) + "; an image holds one engine, so split it");
                return null;
            }
            return engine(engines.values().iterator().next());
        }

        /** The engine of a connection; an unknown one is a problem, reported once per connection. */
        private @Nullable Engine connectionEngine(TestImagesConfiguration.Connection connection)
        {
            Engine engine = engine(connection.engine());
            if (engine == null) {
                String problem = "Connection " + connection.name() + ": the engine '" + connection.engine() + "' is none of mysql, postgres";
                if (!problems.contains(problem)) {
                    problems.add(problem);
                }
            }
            return engine;
        }

        /** Adds the connection to those the image reads, with its offline problems, unless it is there already. */
        private void addConnection(Map<String, ConnectionSpec> connections, String name, @Nullable Engine engine)
        {
            TestImagesConfiguration.Connection connection = connectionsByName.get(name);
            if (connection == null || engine == null || connections.containsKey(name)) {
                return;
            }
            Engine own = connectionEngine(connection);
            if (own == null) {
                return;
            }
            if (own != engine) {
                problems.add("Connection " + name + " is a " + connection.engine() + " connection, but the image is a " + (engine == Engine.MYSQL ? "mysql" : "postgres")
                    + " image");
                return;
            }
            Timeouts timeouts;
            try {
                TestImagesConfiguration.Timeouts given = connection.timeouts();
                timeouts = new Timeouts(given.statement(), given.lock(), given.connect());
            } catch (IllegalArgumentException e) {
                problems.add("Connection " + name + ": " + message(e));
                return;
            }
            @Nullable ConnectionSpec spec = switch (connection) {
                case TestImagesConfiguration.Jdbc jdbc -> new ConnectionSpec.Jdbc(name, own, jdbc.url(), jdbc.username(), null, timeouts);
                case TestImagesConfiguration.CloudSql cloudSql -> cloudSql(cloudSql, own, timeouts);
            };
            if (spec == null) {
                return;
            }
            boolean signInModeKnown = !(connection instanceof TestImagesConfiguration.CloudSql cloudSql) || iamAuthentication(cloudSql) != null;
            problems.addAll(Connections.problems(spec, signInModeKnown));
            connections.put(name, spec);
        }

        private ConnectionSpec.@Nullable CloudSql cloudSql(TestImagesConfiguration.CloudSql cloudSql, Engine engine, Timeouts timeouts)
        {
            ConnectionSpec.IpType ipType = null;
            String givenIpType = cloudSql.ipType();
            if (givenIpType != null) {
                try {
                    ipType = ConnectionSpec.IpType.parse(givenIpType);
                } catch (IllegalArgumentException e) {
                    problems.add("Connection " + cloudSql.name() + ": " + message(e));
                    return null;
                }
            }
            File credentialsFile = cloudSql.credentialsFile();
            Path credentials = credentialsFile == null ? null : absolute(credentialsFile, "the credentials file of the connection " + cloudSql.name());
            return new ConnectionSpec.CloudSql(cloudSql.name(), engine, cloudSql.instance(), cloudSql.username(), ipType, credentials, cloudSql.impersonateServiceAccount(),
                Boolean.FALSE.equals(iamAuthentication(cloudSql)) ? PASSWORD_PLACEHOLDER : null, cloudSql.database(), timeouts);
        }

        /** The sign-in mode as given, else by whether the connection has a password; null in an offline check that was not given it. */
        private @Nullable Boolean iamAuthentication(TestImagesConfiguration.CloudSql cloudSql)
        {
            Boolean given = cloudSql.iamAuthentication();
            if (given != null || connectionsWithPassword == null) {
                return given;
            }
            return !connectionsWithPassword.contains(cloudSql.name());
        }

        private @Nullable DataSelection database(TestImagesConfiguration.Database database, Map<String, String> refs)
        {
            String schemaName = Objects.requireNonNullElse(database.schemaName(), database.name());
            String ref = database.connection() + "." + schemaName;
            String earlier = refs.putIfAbsent(ref, database.name());
            if (earlier != null) {
                problems.add("The databases " + earlier + " and " + database.name() + " both read " + ref);
            }
            if (database.include().isEmpty()) {
                problems.add(ref + ": the database " + database.name() + " needs at least one include");
            }
            Set<ObjectKind> kinds = kinds(ref, database.kinds());
            List<DataTable> tables = database.data().stream().map(table -> new DataTable(table.name(), table.where(), table.maxRows(), table.migrationHistory())).toList();
            if (database.include().isEmpty() || kinds == null || !connectionsByName.containsKey(database.connection())) {
                return null;
            }
            DatabaseSelection selection = new DatabaseSelection(database.connection(), schemaName, database.include(), database.exclude(), kinds,
                DataSelection.historyTables(tables));
            for (DataTable table : tables) {
                if (!table.migrationHistory() && !selection.selectsByName(table.name())) {
                    problems.add(ref + ": the data table " + table.name() + " is not selected by the includes and excludes; include it, or remove it from the data tables");
                }
            }
            return new DataSelection(selection, tables);
        }

        private @Nullable Set<ObjectKind> kinds(String ref, @Nullable Set<String> names)
        {
            if (names == null) {
                return DatabaseSelection.DEFAULT_KINDS;
            }
            Set<ObjectKind> kinds = EnumSet.noneOf(ObjectKind.class);
            boolean valid = true;
            for (String name : new TreeSet<>(names)) {
                ObjectKind kind = Stream.of(ObjectKind.values()).filter(value -> value.name().equals(name.toUpperCase(Locale.ROOT))).findFirst().orElse(null);
                if (kind == null) {
                    problems.add(ref + ": the kind '" + name + "' is none of " + Stream.of(ObjectKind.values()).map(ObjectKind::name).collect(Collectors.joining(", ")));
                    valid = false;
                } else {
                    kinds.add(kind);
                }
            }
            return valid ? kinds : null;
        }

        private @Nullable ImageSpec spec(TestImagesConfiguration.Image image, @Nullable Engine engine)
        {
            TestImagesConfiguration.Container container = image.container();
            if ((container.base() == null) == (container.dockerfile() == null)) {
                problems.add("The image needs exactly one of a base image and a Dockerfile");
            }
            Path dockerfile = null;
            File givenDockerfile = container.dockerfile();
            if (givenDockerfile != null) {
                dockerfile = existingFile(givenDockerfile, "Dockerfile");
            }
            List<String> platforms = Objects.requireNonNullElse(container.platforms(), DEFAULT_PLATFORMS);
            if (platforms.isEmpty()) {
                problems.add("The image needs at least one platform, such as linux/amd64");
            }
            for (String platform : platforms) {
                if (!PLATFORM.matcher(platform).matches()) {
                    problems.add("The platform '" + platform + "' is not <os>/<architecture>, such as linux/amd64 or linux/arm64");
                }
            }
            BakeMode bake = bake(image.bake());
            List<Path> before = existingFiles(image.before(), "before file");
            List<Path> after = existingFiles(image.after(), "after file");

            TestImagesConfiguration.Credentials credentials = image.credentials();
            if (engine == Engine.POSTGRESQL && credentials.rootPassword() != null) {
                problems.add("The credentials have a root password, which only a MySQL image has; remove it");
            }
            ImageCredentials imageCredentials = null;
            try {
                imageCredentials = new ImageCredentials(credentials.user(), credentials.password(), credentials.database(), credentials.rootPassword());
            } catch (IllegalArgumentException e) {
                problems.add(message(e));
            }
            if (engine == null || bake == null || imageCredentials == null || platforms.isEmpty() || before.size() != image.before().size()
                || after.size() != image.after().size() || (container.base() == null) == (dockerfile == null)) {
                return null;
            }
            try {
                return new ImageSpec(engine, container.base(), dockerfile, platforms, bake, imageCredentials, before, after);
            } catch (IllegalArgumentException e) {
                problems.add(message(e));
                return null;
            }
        }

        private @Nullable BakeMode bake(@Nullable String value)
        {
            if (value == null) {
                return BakeMode.DATA_DIR;
            }
            for (BakeMode mode : BakeMode.values()) {
                if (mode.configValue().equals(value)) {
                    return mode;
                }
            }
            problems.add("The bake mode '" + value + "' is none of data-dir, init-scripts");
            return null;
        }

        private @Nullable Definers definers(TestImagesConfiguration.Image image, @Nullable Engine engine)
        {
            String value = image.definers();
            if (value == null) {
                return Definers.KEEP;
            }
            Definers definers = switch (value) {
                case "keep" -> Definers.KEEP;
                case "rewrite" -> Definers.REWRITE;
                default -> null;
            };
            if (definers == null) {
                problems.add("The definers setting '" + value + "' is none of keep, rewrite");
            } else if (definers == Definers.REWRITE && engine == Engine.POSTGRESQL) {
                problems.add("The definers setting rewrite is for MySQL images only; PostgreSQL objects have owners, and the image's user owns them all");
            }
            return definers;
        }

        private List<TagReference> references(TestImagesConfiguration.Image image)
        {
            List<TagReference> references = new ArrayList<>();
            for (TestImagesConfiguration.Reference reference : image.references()) {
                Path file = absolute(reference.file(), "the reference file");
                if (file == null) {
                    continue;
                }
                references.add(tagReference(reference, file));
            }
            if (references.size() == image.references().size()) {
                problems.addAll(TagReferences.check(references));
            }
            return references;
        }

        private static TagReference tagReference(TestImagesConfiguration.Reference reference, Path file)
        {
            return switch (reference) {
                case TestImagesConfiguration.ConstantReference constant -> new TagReference.Constant(file, constant.constant());
                case TestImagesConfiguration.RegexReference regex -> new TagReference.Regex(file, regex.regex());
            };
        }

        private List<ArchiveRule> archiveRules(TestImagesConfiguration.Image image, @Nullable Engine engine, Map<String, ConnectionSpec> connections,
            Map<String, HistorySource> histories, List<Path> inputs)
        {
            List<ArchiveRule> rules = new ArrayList<>();
            List<Path> earlierTargets = new ArrayList<>();
            int number = 0;
            for (TestImagesConfiguration.ArchiveRule rule : image.archiveRules()) {
                number++;
                String name = "Archive rule " + number;
                Path source = absolute(rule.source(), "the source of " + name.toLowerCase(Locale.ROOT));
                Path target = absolute(rule.target(), "the target of " + name.toLowerCase(Locale.ROOT));
                if (source != null) {
                    inputs.add(source);
                    if (!Files.isDirectory(source) && !earlierTargets.contains(source.normalize())) {
                        problems.add(name + ": the source folder " + source + " does not exist, and no earlier rule creates it");
                    }
                }
                if (target != null) {
                    inputs.add(target);
                    Path parent = target.normalize().getParent();
                    if (!Files.isDirectory(target) && (parent == null || (!Files.isDirectory(parent) && !earlierTargets.contains(parent)))) {
                        problems.add(name + ": the target folder " + target + " does not exist, and neither does its parent folder");
                    } else if (Files.exists(target) && !Files.isDirectory(target)) {
                        problems.add(name + ": the target " + target + " is no folder");
                    }
                    earlierTargets.add(target.normalize());
                }
                OlderThan olderThan = null;
                try {
                    olderThan = OlderThan.parse(rule.olderThan());
                } catch (IllegalArgumentException e) {
                    problems.add(name + ": " + message(e));
                }
                HistorySource history = history(image, name, rule.history());
                if (history == null) {
                    continue;
                }
                List<HistorySource> checks = new ArrayList<>();
                boolean valid = source != null && target != null && olderThan != null;
                for (TestImagesConfiguration.AppliedOn appliedOn : rule.appliedOn()) {
                    if (!connectionsByName.containsKey(appliedOn.connection())) {
                        problems.add(name + ": the production history on " + appliedOn.connection() + " names a connection that does not exist; the connections are "
                            + connectionsByName.keySet());
                        valid = false;
                        continue;
                    }
                    addConnection(connections, appliedOn.connection(), engine);
                    checks.add(new HistorySource(appliedOn.connection(), Objects.requireNonNullElse(appliedOn.schema(), history.schema()),
                        Objects.requireNonNullElse(appliedOn.table(), history.table())));
                }
                if (rule.appliedOn().isEmpty()) {
                    checks.add(history);
                } else if (!checks.contains(history)) {
                    warnings.add(name + ": the production histories it checks do not include the image's own history " + history.key()
                        + "; a migration that only the image's database lacks could move");
                }
                checks.forEach(check -> histories.put(check.key(), check));
                if (valid && source != null && target != null && olderThan != null) {
                    rules.add(new ArchiveRule(source, target, olderThan, checks.stream().map(HistorySource::key).distinct().toList()));
                }
            }
            return rules;
        }

        /** The history a rule names, or the one history table the image marks. */
        private @Nullable HistorySource history(TestImagesConfiguration.Image image, String rule, TestImagesConfiguration.@Nullable History history)
        {
            List<HistorySource> marked = new ArrayList<>();
            Map<String, TestImagesConfiguration.Database> byName = new LinkedHashMap<>();
            for (TestImagesConfiguration.Database database : image.databases()) {
                byName.putIfAbsent(database.name(), database);
                String schemaName = Objects.requireNonNullElse(database.schemaName(), database.name());
                database.data().stream().filter(TestImagesConfiguration.DataTable::migrationHistory)
                    .forEach(table -> marked.add(new HistorySource(database.connection(), schemaName, table.name())));
            }
            if (history == null) {
                if (marked.size() == 1) {
                    return marked.getFirst();
                }
                problems.add(rule + ": name the history it checks, because the image marks " + marked.size() + " history tables"
                    + (marked.isEmpty() ? "; mark the Flyway history as a data table with migrationHistory" : ""));
                return null;
            }
            TestImagesConfiguration.Database database = byName.get(history.database());
            if (database == null) {
                problems.add(rule + ": its history names the database " + history.database() + ", which the image does not have");
                return null;
            }
            boolean isHistory = database.data().stream().anyMatch(table -> table.migrationHistory() && table.name().equals(history.table()));
            if (!isHistory) {
                problems.add(rule + ": its history " + history.database() + "." + history.table() + " is not a data table of the database marked as migration history");
                return null;
            }
            return new HistorySource(database.connection(), Objects.requireNonNullElse(database.schemaName(), database.name()), history.table());
        }

        /**
         * The problems between this image and the others, from this image's side, so each image's {@code validate} reports them: the working directories
         * overlap, an input of one image is inside the working directory of the other, which its build deletes, two images archive from one folder, or two
         * images write their tags into the same place of a file.
         */
        private void otherImages(TestImagesConfiguration.Image image, Path workingDirectory, List<TagReference> references, List<Path> inputs)
        {
            Path ownDirectory = WorkingDirectory.realPath(workingDirectory);
            List<Path> sources = image.archiveRules().stream().map(rule -> rule.source().toPath()).filter(Path::isAbsolute).map(WorkingDirectory::realPath).toList();
            List<TagReferences.Location> locations = references.stream().map(TagReferences::locate).filter(Objects::nonNull).toList();
            for (TestImagesConfiguration.Image other : configuration.images()) {
                if (other.name().equals(image.name())) {
                    continue;
                }
                String both = "The images " + image.name() + " and " + other.name();
                Path otherDirectory = other.workingDirectory().isAbsolute() ? WorkingDirectory.realPath(other.workingDirectory().toPath()) : null;
                if (ownDirectory.equals(otherDirectory)) {
                    problems.add(both + " share the working directory " + workingDirectory + "; give each its own");
                } else {
                    if (otherDirectory != null && (otherDirectory.startsWith(ownDirectory) || ownDirectory.startsWith(otherDirectory))) {
                        problems.add(both + " have nested working directories, " + workingDirectory + " and " + other.workingDirectory()
                            + ", and the build of each deletes the files of the other; give each a folder of its own");
                    }
                    for (Path input : inputs) {
                        if (otherDirectory != null && WorkingDirectory.realPath(input).startsWith(otherDirectory)) {
                            problems.add("The input " + input + " of the image " + image.name() + " is inside the working directory " + other.workingDirectory()
                                + " of the image " + other.name() + ", which every build of " + other.name() + " deletes; move it out");
                        }
                    }
                    for (Path input : otherInputs(other)) {
                        if (WorkingDirectory.realPath(input).startsWith(ownDirectory)) {
                            problems.add("The input " + input + " of the image " + other.name() + " is inside the working directory " + workingDirectory
                                + " of the image " + image.name() + ", which every build of " + image.name() + " deletes; move it out");
                        }
                    }
                }
                for (TestImagesConfiguration.ArchiveRule rule : other.archiveRules()) {
                    Path source = rule.source().toPath();
                    if (source.isAbsolute() && sources.contains(WorkingDirectory.realPath(source))) {
                        problems.add(both + " both archive from " + source.normalize()
                            + "; the second image would never check the files that the first one moved, so let one image archive that folder");
                    }
                }
                for (TestImagesConfiguration.Reference reference : other.references()) {
                    if (!reference.file().isAbsolute()) {
                        continue;
                    }
                    TagReferences.Location location = TagReferences.locate(tagReference(reference, reference.file().toPath()));
                    if (location != null && locations.stream().anyMatch(location::overlaps)) {
                        problems.add(both + " both write their tag into the same place of " + reference.file() + "; give each image a reference of its own");
                    }
                }
            }
        }

        /** The reference files and the archive folders of another image, those with an absolute path. */
        private static List<Path> otherInputs(TestImagesConfiguration.Image image)
        {
            List<Path> inputs = new ArrayList<>();
            image.references().forEach(reference -> inputs.add(reference.file().toPath()));
            image.archiveRules().forEach(rule -> {
                inputs.add(rule.source().toPath());
                inputs.add(rule.target().toPath());
            });
            return inputs.stream().filter(Path::isAbsolute).toList();
        }

        private List<Path> existingFiles(List<File> files, String what)
        {
            List<Path> paths = new ArrayList<>();
            for (File file : files) {
                Path path = existingFile(file, what);
                if (path != null) {
                    paths.add(path);
                }
            }
            return paths;
        }

        private @Nullable Path existingFile(File file, String what)
        {
            Path path = absolute(file, "the " + what);
            if (path != null && Files.isDirectory(path)) {
                problems.add("The " + what + " " + path + " is a directory; name each file in it");
                return null;
            }
            if (path != null && !Files.isRegularFile(path)) {
                problems.add("The " + what + " " + path + " does not exist");
                return null;
            }
            return path;
        }

        private @Nullable Path absolute(File file, String what)
        {
            if (!file.isAbsolute()) {
                problems.add("The path " + file + " of " + what + " is relative; the configuration needs absolute paths");
                return null;
            }
            return file.toPath();
        }
    }
}
