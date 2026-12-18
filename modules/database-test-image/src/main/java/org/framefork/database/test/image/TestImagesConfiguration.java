package org.framefork.database.test.image;

import java.io.File;
import java.io.Serial;
import java.io.Serializable;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * The connections to the production databases and the images built from them, as a tree of plain values.
 *
 * <p>The constructors check only that required values are present. {@link DatabaseTestImages#validate} reports everything else, one line per problem: an
 * unknown option value, a name that refers to nothing, a missing file. A null optional value means its default, which each component names.
 *
 * <p>Every path must be absolute: the library runs in a process whose working directory is not the project's. Every type is {@link Serializable}, so a build
 * tool can hand the tree to an isolated worker. Passwords of the connections are not part of the tree; they travel in {@link RunOptions#passwords()}.
 *
 * @param connections the production databases that images read, by unique name
 * @param images the images, by unique name
 */
public record TestImagesConfiguration(List<Connection> connections, List<Image> images) implements Serializable
{

    @Serial
    private static final long serialVersionUID = 1L;

    public TestImagesConfiguration
    {
        connections = List.copyOf(connections);
        images = List.copyOf(images);
    }

    /** A production database server that the library reads through a read-only session. */
    public sealed interface Connection extends Serializable permits Jdbc, CloudSql
    {

        /** The name that databases and archive rules use to refer to the connection. */
        String name();

        /** {@code mysql} or {@code postgres}. */
        String engine();

        Timeouts timeouts();
    }

    /**
     * A connection through a JDBC URL.
     *
     * @param url a {@code jdbc:mysql:} or {@code jdbc:postgresql:} URL without credentials and without parameters that change timeouts or the session; a
     *     PostgreSQL URL names the database
     * @param username the database user; its password, if it has one, is in {@link RunOptions#passwords()} under the connection's name
     */
    public record Jdbc(String name, String engine, String url, String username, Timeouts timeouts) implements Connection
    {

        @Serial
        private static final long serialVersionUID = 1L;

        public Jdbc
        {
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(engine, "engine");
            Objects.requireNonNull(url, "url");
            Objects.requireNonNull(username, "username");
            Objects.requireNonNull(timeouts, "timeouts");
        }
    }

    /**
     * A connection through the Cloud SQL Java connector, which the build tool puts on the class path.
     *
     * @param instance {@code project:region:instance}
     * @param username with IAM authentication the IAM user as Cloud SQL names it, else the database user. Null with IAM authentication: a build or an archive
     *     run takes the user name of the Google account that signs in, the impersonated service account or the account of the credentials; {@code validate}
     *     accepts it
     * @param iamAuthentication whether the connector signs in with a Google token; when false, the password is in {@link RunOptions#passwords()} under the
     *     connection's name. Null when the caller does not know: {@link DatabaseTestImages#validate} then skips the checks of the user name and of the
     *     impersonation that depend on it, and a build or an archive run signs in with a password when {@link RunOptions#passwords()} has one, else with IAM
     * @param ipType {@code public}, {@code private} or {@code psc}; null lets the connector choose
     * @param credentialsFile a Google credentials file; null uses the application default credentials
     * @param impersonateServiceAccount a service account to act as; needs IAM authentication
     * @param database the database to connect to; required on PostgreSQL
     */
    public record CloudSql(
        String name,
        String engine,
        String instance,
        @Nullable String username,
        @Nullable Boolean iamAuthentication,
        @Nullable String ipType,
        @Nullable File credentialsFile,
        @Nullable String impersonateServiceAccount,
        @Nullable String database,
        Timeouts timeouts
    ) implements Connection
    {

        @Serial
        private static final long serialVersionUID = 1L;

        public CloudSql
        {
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(engine, "engine");
            Objects.requireNonNull(instance, "instance");
            Objects.requireNonNull(timeouts, "timeouts");
        }
    }

    /**
     * The limits of each statement of a read session.
     *
     * @param statement how long one statement may run
     * @param lock how long a statement may wait for a lock
     * @param connect how long opening the connection may take
     */
    public record Timeouts(Duration statement, Duration lock, Duration connect) implements Serializable
    {

        @Serial
        private static final long serialVersionUID = 1L;

        /** 15 seconds per statement, 10 seconds for a lock, 30 seconds to connect. */
        public static final Timeouts DEFAULTS = new Timeouts(Duration.ofSeconds(15), Duration.ofSeconds(10), Duration.ofSeconds(30));

        public Timeouts
        {
            Objects.requireNonNull(statement, "statement");
            Objects.requireNonNull(lock, "lock");
            Objects.requireNonNull(connect, "connect");
        }
    }

    /**
     * One image.
     *
     * @param name matches {@code [a-z][A-Za-z0-9]*}, because build tools derive task names from it
     * @param databases the MySQL databases or PostgreSQL schemas the image holds, all from connections of one engine
     * @param before SQL files that run before the production schema, at most 10
     * @param after SQL files that run after the schema, the rows and the triggers, at most 10
     * @param bake {@code data-dir}, the default, bakes a started data directory; {@code init-scripts} leaves the scripts to the image's first start
     * @param definers MySQL only: {@code keep}, the default, keeps the production definers of views, routines and triggers and creates the missing
     *     accounts locked; {@code rewrite} makes the credentials user the definer
     * @param workingDirectory the directory the library owns and writes on every build; it must be empty, new, or written by an earlier build
     * @param references files that pin the image's tag, rewritten after every build
     * @param archiveRules rules that move applied migrations into archive folders, in the order they run
     */
    public record Image(
        String name,
        List<Database> databases,
        List<File> before,
        List<File> after,
        Container container,
        @Nullable String bake,
        @Nullable String definers,
        Credentials credentials,
        File workingDirectory,
        List<Reference> references,
        List<ArchiveRule> archiveRules
    ) implements Serializable
    {

        @Serial
        private static final long serialVersionUID = 1L;

        public Image
        {
            Objects.requireNonNull(name, "name");
            databases = List.copyOf(databases);
            before = List.copyOf(before);
            after = List.copyOf(after);
            Objects.requireNonNull(container, "container");
            Objects.requireNonNull(credentials, "credentials");
            Objects.requireNonNull(workingDirectory, "workingDirectory");
            references = List.copyOf(references);
            archiveRules = List.copyOf(archiveRules);
        }
    }

    /**
     * One MySQL database or PostgreSQL schema of an image.
     *
     * @param name the name archive rules use to refer to the entry
     * @param connection the name of its connection
     * @param schemaName the MySQL database or the PostgreSQL schema; null means the entry's name. The image keeps the name.
     * @param include names or globs ({@code *}, {@code ?}, {@code [...]}) of the tables and views to copy; at least one
     * @param exclude globs of tables and views to leave out; a literal include beats them
     * @param kinds the object kinds to copy, such as {@code TABLE}, {@code VIEW} or {@code FUNCTION}; null means every kind but {@code EVENT}
     * @param data the tables whose rows the image holds
     */
    public record Database(
        String name,
        String connection,
        @Nullable String schemaName,
        List<String> include,
        List<String> exclude,
        @Nullable Set<String> kinds,
        List<DataTable> data
    ) implements Serializable
    {

        @Serial
        private static final long serialVersionUID = 1L;

        public Database
        {
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(connection, "connection");
            include = List.copyOf(include);
            exclude = List.copyOf(exclude);
            kinds = kinds == null ? null : Set.copyOf(kinds);
            data = List.copyOf(data);
        }
    }

    /**
     * A table whose production rows the image holds.
     *
     * @param where a condition on the rows, which the library checks for anything but a plain filter
     * @param maxRows the most rows to copy, from 1 to 10,000; null means 1,000. The build fails when the table has more.
     * @param migrationHistory whether it is a Flyway history: copied whole, never empty, and the history that archive rules check by default
     */
    public record DataTable(String name, @Nullable String where, @Nullable Integer maxRows, boolean migrationHistory) implements Serializable
    {

        @Serial
        private static final long serialVersionUID = 1L;

        public DataTable
        {
            Objects.requireNonNull(name, "name");
        }
    }

    /**
     * The container image.
     *
     * @param repository the repository without a tag, such as {@code registry.example.com/team/shop-mysql}
     * @param base the base image, pinned to an exact version; exactly one of this and {@code dockerfile}
     * @param dockerfile a Dockerfile whose stages are the base
     * @param platforms the platforms of a pushed image; null means {@code linux/amd64} and {@code linux/arm64}
     */
    public record Container(String repository, @Nullable String base, @Nullable File dockerfile, @Nullable List<String> platforms) implements Serializable
    {

        @Serial
        private static final long serialVersionUID = 1L;

        public Container
        {
            Objects.requireNonNull(repository, "repository");
            platforms = platforms == null ? null : List.copyOf(platforms);
        }
    }

    /**
     * The account the tests sign in with, baked into the image.
     *
     * @param database the database the image creates for the user
     * @param rootPassword MySQL only; null means {@code password}
     */
    public record Credentials(String user, String password, String database, @Nullable String rootPassword) implements Serializable
    {

        @Serial
        private static final long serialVersionUID = 1L;

        public Credentials
        {
            Objects.requireNonNull(user, "user");
            Objects.requireNonNull(password, "password");
            Objects.requireNonNull(database, "database");
        }

        @Override
        public String toString()
        {
            return "Credentials[user=" + user + ", database=" + database + "]";
        }
    }

    /** A file that holds the image's tag. Each reference must match exactly once. */
    public sealed interface Reference extends Serializable permits ConstantReference, RegexReference
    {

        File file();
    }

    /** {@code <constant> = "<tag>"}, as in a Java, Kotlin or Python constant. */
    public record ConstantReference(File file, String constant) implements Reference
    {

        @Serial
        private static final long serialVersionUID = 1L;

        public ConstantReference
        {
            Objects.requireNonNull(file, "file");
            Objects.requireNonNull(constant, "constant");
        }
    }

    /** A regular expression in multi-line mode whose one group holds the tag. */
    public record RegexReference(File file, String regex) implements Reference
    {

        @Serial
        private static final long serialVersionUID = 1L;

        public RegexReference
        {
            Objects.requireNonNull(file, "file");
            Objects.requireNonNull(regex, "regex");
        }
    }

    /**
     * Moves the versioned migrations of {@code source} that are older than {@code olderThan} and applied on every production history into {@code target}.
     *
     * @param olderThan {@code <number> <unit>}, with the unit day, week, month or year, such as {@code 3 months}
     * @param history the history table of the image that names the table checked on each connection; null when the image marks exactly one
     * @param appliedOn the production histories that must have applied a migration; empty means the image's own history
     */
    public record ArchiveRule(File source, File target, String olderThan, @Nullable History history, List<AppliedOn> appliedOn) implements Serializable
    {

        @Serial
        private static final long serialVersionUID = 1L;

        public ArchiveRule
        {
            Objects.requireNonNull(source, "source");
            Objects.requireNonNull(target, "target");
            Objects.requireNonNull(olderThan, "olderThan");
            appliedOn = List.copyOf(appliedOn);
        }
    }

    /**
     * A history table of the image.
     *
     * @param database the name of a database entry of the image
     * @param table one of its data tables marked as a migration history
     */
    public record History(String database, String table) implements Serializable
    {

        @Serial
        private static final long serialVersionUID = 1L;

        public History
        {
            Objects.requireNonNull(database, "database");
            Objects.requireNonNull(table, "table");
        }
    }

    /**
     * A production history that must have applied a migration before it moves.
     *
     * @param connection the name of a connection of the image's engine
     * @param schema the MySQL database or PostgreSQL schema; null means the schema of the rule's history
     * @param table null means the table of the rule's history
     */
    public record AppliedOn(String connection, @Nullable String schema, @Nullable String table) implements Serializable
    {

        @Serial
        private static final long serialVersionUID = 1L;

        public AppliedOn
        {
            Objects.requireNonNull(connection, "connection");
        }
    }
}
