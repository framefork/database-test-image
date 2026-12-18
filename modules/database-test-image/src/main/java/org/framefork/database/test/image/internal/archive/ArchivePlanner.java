package org.framefork.database.test.image.internal.archive;

import java.io.IOException;
import java.io.Serial;
import java.nio.charset.CharacterCodingException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Consumer;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;

/**
 * Decides which applied migrations move into an archive folder. It reads the folders and the migrations, and moves nothing.
 *
 * <p>A versioned SQL migration of a rule's source folder moves when all of these hold:
 *
 * <ul>
 *   <li>the timestamp at the start of its version, read in UTC, is before the cutoff, which is the rule's age before now;</li>
 *   <li>it is not the newest versioned migration of the folder, because Flyway reports archived migrations as "future" instead of "missing" when no newer
 *     one is left;</li>
 *   <li>in every history of the rule, the row of its version with the highest installed rank is a successful {@code SQL} row.</li>
 * </ul>
 *
 * <p>When that row's checksum differs from the file's, somebody edited the migration after it was applied, and planning fails.
 *
 * <p>Rules run in their order, and a later rule sees the moves of the earlier ones: a migration can move from the migration folder into a first archive
 * folder and on into a second one in one run. Only files directly in the source folder count; subfolders are not searched. A migration that is a symbolic
 * link stays. Folders are compared by their real paths, so two rules that name one folder, one of them through a link, see the same files; moves and
 * messages keep the paths the rules give.
 */
public final class ArchivePlanner
{

    private ArchivePlanner()
    {
    }

    /**
     * Plans the moves of every rule.
     *
     * @param histories the rows of each history table, by the names that the rules use
     * @param log receives a line per rule, and one per migration that is old enough but stays
     * @throws ArchiveException with one line per problem, when a folder is missing, a migration has no timestamp version or was edited after it was applied,
     *     a file is not UTF-8, or a moved file would replace another one
     */
    public static ArchivePlan plan(List<ArchiveRule> rules, Map<String, List<HistoryRow>> histories, Instant now, Consumer<String> log)
    {
        for (ArchiveRule rule : rules) {
            for (String history : rule.histories()) {
                if (!histories.containsKey(history)) {
                    throw new IllegalArgumentException("No rows were given for the history " + history);
                }
            }
        }

        Planning planning = new Planning(histories, LocalDateTime.ofInstant(now, ZoneOffset.UTC), log);
        for (ArchiveRule rule : rules) {
            planning.plan(rule);
        }
        if (!planning.problems.isEmpty()) {
            throw new ArchiveException(planning.problems);
        }
        return new ArchivePlan(planning.moves);
    }

    /**
     * Returns the time at the start of a version, in UTC: {@code yyyyMMddHHmmss} when the version has at least 14 digits, else {@code yyyyMMddHHmm}.
     *
     * @return null when the version has fewer than 12 digits or they are no valid time
     */
    static @Nullable LocalDateTime timestamp(MigrationVersion version)
    {
        String digits = version.text().replace(".", "");
        try {
            if (digits.length() >= 14) {
                return LocalDateTime.of(number(digits, 0, 4), number(digits, 4, 6), number(digits, 6, 8), number(digits, 8, 10), number(digits, 10, 12), number(digits, 12, 14));
            }
            if (digits.length() >= 12) {
                return LocalDateTime.of(number(digits, 0, 4), number(digits, 4, 6), number(digits, 6, 8), number(digits, 8, 10), number(digits, 10, 12));
            }
        } catch (DateTimeException e) {
            return null;
        }
        return null;
    }

    private static int number(String digits, int start, int end)
    {
        return Integer.parseInt(digits.substring(start, end));
    }

    /**
     * Returns the migration a file name holds, {@code V<version>__<description>.sql} or {@code V<version>.sql}, or null when it is none. The prefix is case
     * sensitive and the suffix is not, as in Flyway.
     */
    static @Nullable MigrationVersion versionOf(String fileName)
    {
        if (!fileName.startsWith("V") || !fileName.toLowerCase(Locale.ROOT).endsWith(".sql")) {
            return null;
        }
        String name = fileName.substring(1, fileName.length() - ".sql".length());
        int separator = name.indexOf("__");
        return MigrationVersion.parse(separator == -1 ? name : name.substring(0, separator));
    }

    /** A path leads through more symbolic links than any sane folder does, so they form a loop. */
    private static final class LinkLoop extends Exception
    {

        @Serial
        private static final long serialVersionUID = 1L;
    }

    private static final class Planning
    {

        /** For each history, its row with the highest installed rank per version. */
        private final Map<String, Map<MigrationVersion, HistoryRow>> latestRows = new HashMap<>();

        private final LocalDateTime now;

        private final Consumer<String> log;

        /**
         * The entries of each folder as the moves planned so far leave them, by name, each with the path its content is read from. Keyed by the folder's real
         * path, so a folder named through a symbolic link is the same folder.
         */
        private final Map<Path, Map<String, Path>> folders = new HashMap<>();

        /** The real paths of the target folders that do not exist yet and that a move will create: the real path of the parent, plus the name. */
        private final Set<Path> plannedFolders = new HashSet<>();

        private final List<ArchivePlan.Move> moves = new ArrayList<>();

        private final List<String> problems = new ArrayList<>();

        private Planning(Map<String, List<HistoryRow>> histories, LocalDateTime now, Consumer<String> log)
        {
            for (Map.Entry<String, List<HistoryRow>> history : histories.entrySet()) {
                Map<MigrationVersion, HistoryRow> latest = new HashMap<>();
                for (HistoryRow row : history.getValue()) {
                    String text = row.version();
                    MigrationVersion version = text == null ? null : MigrationVersion.parse(text);
                    if (version != null) {
                        latest.merge(version, row, (a, b) -> a.installedRank() >= b.installedRank() ? a : b);
                    }
                }
                latestRows.put(history.getKey(), latest);
            }
            this.now = now;
            this.log = log;
        }

        private void plan(ArchiveRule rule)
        {
            Path source;
            Path target;
            try {
                source = folderKey(rule.source());
            } catch (LinkLoop e) {
                problems.add("The archive source " + rule.source() + " is a loop of symbolic links");
                return;
            }
            try {
                target = folderKey(rule.target());
            } catch (LinkLoop e) {
                problems.add("The archive target " + rule.target() + " is a loop of symbolic links");
                return;
            }
            if (!isFolder(source)) {
                problems.add("The archive source " + rule.source() + " is not a folder");
                return;
            }
            if (source.equals(target)) {
                problems.add("The archive source " + rule.source() + " and target " + rule.target() + " are the same folder");
                return;
            }
            if (!isFolder(target)) {
                Path parent = target.getParent();
                if (Files.isSymbolicLink(rule.target())) {
                    problems.add("The archive target " + rule.target() + " is a symbolic link to a folder that does not exist, and no earlier rule creates it");
                    return;
                }
                if (Files.exists(target, LinkOption.NOFOLLOW_LINKS) || Files.exists(rule.target(), LinkOption.NOFOLLOW_LINKS)) {
                    problems.add("The archive target " + rule.target() + " exists and is not a folder");
                    return;
                }
                if (parent == null || !isFolder(parent) || !foldersBeforeDotDotExist(rule.target())) {
                    problems.add("The parent folder of the archive target " + rule.target() + " does not exist; create it, or point the target into an existing folder");
                    return;
                }
                plannedFolders.add(target);
            }

            Map<String, Path> sourceFiles;
            Map<String, Path> targetFiles;
            try {
                sourceFiles = files(source);
                targetFiles = files(target);
            } catch (IOException e) {
                problems.add("Cannot list the archive folders of " + rule.source() + ": " + e.getMessage());
                return;
            }

            TreeMap<MigrationVersion, String> migrations = new TreeMap<>();
            Set<String> links = new HashSet<>();
            boolean valid = true;
            for (String name : sourceFiles.keySet().stream().sorted().toList()) {
                MigrationVersion version = versionOf(name);
                Path file = sourceFiles.get(name);
                if (version == null || file == null) {
                    continue;
                }
                if (Files.isSymbolicLink(file)) {
                    links.add(name);
                } else if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
                    continue;
                }
                String other = migrations.putIfAbsent(version, name);
                if (other != null) {
                    problems.add(rule.source().resolve(name) + ": has the same version as " + other + ", which Flyway refuses");
                    valid = false;
                } else if (timestamp(version) == null) {
                    problems.add(rule.source().resolve(name) + ": archiving needs versions that start with a time, yyyyMMddHHmm or yyyyMMddHHmmss in UTC");
                    valid = false;
                }
            }
            if (!valid || migrations.isEmpty()) {
                log.accept("Archive " + rule.source() + " -> " + rule.target() + " (older than " + rule.olderThan() + "): 0 to move, " + migrations.size() + " kept");
                return;
            }

            LocalDateTime cutoff = rule.olderThan().before(now);
            MigrationVersion newest = migrations.lastKey();
            int moved = 0;
            for (Map.Entry<MigrationVersion, String> migration : migrations.entrySet()) {
                MigrationVersion version = migration.getKey();
                String name = migration.getValue();
                Path shown = rule.source().resolve(name);
                LocalDateTime time = timestamp(version);
                if (time == null || !time.isBefore(cutoff)) {
                    continue;
                }
                if (version.equals(newest)) {
                    log.accept("Keeping " + shown + ": the newest migration of a folder stays, so that Flyway reports the archived ones as missing");
                    continue;
                }
                if (links.contains(name)) {
                    log.accept("Keeping " + shown + ": a symbolic link, which archiving does not move");
                    continue;
                }
                Path origin = sourceFiles.get(name);
                if (origin != null && applied(origin, shown, version, rule) && move(rule, sourceFiles, targetFiles, name)) {
                    moved++;
                }
            }
            log.accept("Archive " + rule.source() + " -> " + rule.target() + " (older than " + rule.olderThan() + "): " + moved + " to move, " + (migrations.size() - moved)
                + " kept");
        }

        /**
         * Whether every history of the rule applied this migration with its current content. Adds a problem when one applied other content.
         *
         * @param origin the path the content is read from
         * @param shown the path messages name, in the folder of the rule
         */
        private boolean applied(Path origin, Path shown, MigrationVersion version, ArchiveRule rule)
        {
            List<String> notApplied = new ArrayList<>();
            Integer checksum = null;
            boolean failed = false;
            for (String history : rule.histories()) {
                HistoryRow row = latestRows.getOrDefault(history, Map.of()).get(version);
                if (row == null || !"SQL".equals(row.type()) || !row.success()) {
                    notApplied.add(history);
                    continue;
                }
                if (row.checksum() == null) {
                    problems.add(shown + ": the row of version " + row.version() + " in " + history
                        + " is a successful SQL migration without a checksum, so archiving cannot tell whether the file is the applied one");
                    failed = true;
                    continue;
                }
                if (checksum == null) {
                    try {
                        checksum = FlywayChecksum.of(Files.readAllBytes(origin));
                    } catch (CharacterCodingException e) {
                        problems.add(shown + ": is not UTF-8 text, the only encoding archiving supports");
                        return false;
                    } catch (IOException e) {
                        problems.add(shown + ": cannot read the file: " + e.getMessage());
                        return false;
                    }
                }
                if (!checksum.equals(row.checksum())) {
                    problems.add(shown + ": its checksum " + checksum + " differs from " + row.checksum() + " in " + history
                        + ", so the file changed after it was applied there; restore the applied content before archiving");
                    failed = true;
                }
            }
            if (failed) {
                return false;
            }
            if (!notApplied.isEmpty()) {
                log.accept("Keeping " + shown + ": not applied successfully on " + String.join(", ", notApplied));
                return false;
            }
            return true;
        }

        /** Plans the move of a migration and of its {@code .conf} file. Returns false, with a problem, when the target already holds one of the names. */
        private boolean move(ArchiveRule rule, Map<String, Path> sourceFiles, Map<String, Path> targetFiles, String name)
        {
            List<String> names = new ArrayList<>(List.of(name));
            if (sourceFiles.containsKey(name + ".conf")) {
                names.add(name + ".conf");
            }
            for (String moving : names) {
                if (targetFiles.containsKey(moving)) {
                    problems.add(rule.source().resolve(moving) + ": cannot move to " + rule.target().resolve(moving) + ", a file of that name is there already");
                    return false;
                }
            }
            for (String moving : names) {
                Path origin = Objects.requireNonNull(sourceFiles.remove(moving));
                targetFiles.put(moving, origin);
                moves.add(new ArchivePlan.Move(rule.source().resolve(moving), rule.target().resolve(moving)));
            }
            return true;
        }

        /**
         * The real path of a folder that exists. For one that does not, the key of its parent plus its name, so a planned folder has one key whatever path
         * names it, a link to it included. Without an existing ancestor, the absolute path.
         */
        private Path folderKey(Path folder) throws LinkLoop
        {
            return folderKey(folder, 0);
        }

        /**
         * Whether the folder before every {@code ..} of the path exists or is planned. The key of a path reads {@code ..} as text, while the system needs
         * {@code missing} to exist for {@code missing/../new}.
         */
        private boolean foldersBeforeDotDotExist(Path path)
        {
            Path absolute = path.toAbsolutePath();
            Path root = absolute.getRoot();
            for (int i = 1; i < absolute.getNameCount(); i++) {
                if ("..".equals(absolute.getName(i).toString())) {
                    Path before = absolute.subpath(0, i);
                    try {
                        if (!isFolder(folderKey(root == null ? before : root.resolve(before)))) {
                            return false;
                        }
                    } catch (LinkLoop e) {
                        return false;
                    }
                }
            }
            return true;
        }

        private Path folderKey(Path folder, int links) throws LinkLoop
        {
            Path absolute = folder.toAbsolutePath();
            if (Files.isDirectory(absolute)) {
                try {
                    return absolute.toRealPath();
                } catch (IOException e) {
                    return absolute.normalize();
                }
            }
            Path parent = absolute.getParent();
            // A link to a folder that a move will create: follow it, but not around a loop of links.
            if (Files.isSymbolicLink(absolute)) {
                if (links >= 40) {
                    throw new LinkLoop();
                }
                try {
                    Path linked = Files.readSymbolicLink(absolute);
                    return folderKey(parent == null ? linked : parent.resolve(linked), links + 1);
                } catch (IOException e) {
                    return absolute.normalize();
                }
            }
            Path name = absolute.getFileName();
            if (parent == null || name == null || "..".equals(name.toString()) || ".".equals(name.toString())) {
                return absolute.normalize();
            }
            return folderKey(parent, links).resolve(name);
        }

        private boolean isFolder(Path key)
        {
            return Files.isDirectory(key) || plannedFolders.contains(key);
        }

        /** The entries directly in a folder, as the moves planned so far leave them. Folders count too, as names a move cannot take. */
        private Map<String, Path> files(Path key) throws IOException
        {
            Map<String, Path> files = folders.get(key);
            if (files != null) {
                return files;
            }
            files = new HashMap<>();
            if (Files.isDirectory(key)) {
                try (Stream<Path> entries = Files.list(key)) {
                    for (Path entry : entries.toList()) {
                        files.put(entry.getFileName().toString(), entry);
                    }
                }
            }
            folders.put(key, files);
            return files;
        }
    }
}
