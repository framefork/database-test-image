package org.framefork.database.test.image.internal.reference;

import java.io.IOException;
import java.io.Serial;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.AccessDeniedException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFileAttributeView;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;
import org.jspecify.annotations.Nullable;

/**
 * Writes an image tag into the files that pin it.
 *
 * <p>Every reference must match exactly once, and its capture must be a non-empty text on one line. All references are applied to the contents in memory first, in their
 * order, so several references to one file see each other's changes. A file is written only when every reference succeeded, and only when its content
 * changed: writing the tag that a file already holds leaves the file alone.
 *
 * <p>Files are read and written as UTF-8. Only the bytes of the tag change; the rest of the file, its line endings and a byte order mark included, stays
 * as it was. A file that is not valid UTF-8 is a problem, because a rewrite could damage it.
 */
public final class TagReferences
{

    /** A Docker tag: a word character, then up to 127 word characters, dots and dashes. */
    private static final Pattern TAG = Pattern.compile("\\w[\\w.-]{0,127}");

    private static final Pattern CONSTANT_NAME = Pattern.compile("\\p{javaJavaIdentifierStart}\\p{javaJavaIdentifierPart}*");

    /** What {@link #check} puts in place of the tag, so it runs the same matching as {@link #write} without knowing the tag. */
    private static final String CHECK_TAG = "000000000000-000000000000";

    private TagReferences()
    {
    }

    /**
     * Returns one line per problem that would stop {@link #write}, in the order of the references, and writes nothing. An empty list means that every
     * reference matches exactly once. A file in a directory without write permission is a problem even when it already holds the tag, because this method
     * does not know the tag.
     */
    public static List<String> check(List<TagReference> references)
    {
        return plan(references, CHECK_TAG).problems;
    }

    /**
     * Where the value of a reference is in its file.
     *
     * @param file the real path of the file
     * @param start the index of the value's first character in the file's text
     * @param end the index after the value's last character
     */
    public record Location(Path file, int start, int end)
    {

        public boolean overlaps(Location other)
        {
            return file.equals(other.file) && start < other.end && other.start < end;
        }
    }

    /** Returns where the reference's value is, or null when it does not match exactly once or its file cannot be read; {@link #check} names the reason. */
    public static @Nullable Location locate(TagReference reference)
    {
        Found found = find(reference);
        return found == null ? null : found.location();
    }

    /** Returns the value the reference holds now, or null when it does not match exactly once or its file cannot be read. */
    public static @Nullable String current(TagReference reference)
    {
        Found found = find(reference);
        return found == null ? null : found.value();
    }

    private record Found(Location location, String value)
    {
    }

    private static @Nullable Found find(TagReference reference)
    {
        Pattern pattern;
        Path real;
        try {
            pattern = pattern(reference);
            real = reference.file().toRealPath();
        } catch (InvalidReference | IOException e) {
            return null;
        }
        FileContent file = read(reference.file(), real);
        if (file.error != null) {
            return null;
        }
        Matcher matcher = pattern.matcher(file.content);
        if (!matcher.find() || matcher.start(1) < 0 || matcher.start(1) == matcher.end(1)) {
            return null;
        }
        Found found = new Found(new Location(real, matcher.start(1), matcher.end(1)), matcher.group(1));
        return matcher.find() ? null : found;
    }

    /**
     * Writes {@code tag} into every reference, or into none of them.
     *
     * <p>Each file is written to a temporary file in its directory, which then replaces it. So a file with several hard links stops sharing its content
     * with the other links, and the new file keeps only the permission bits of the old one: not its owner, group, access control list, extended attributes
     * or times. A symbolic link stays a link, because the file behind it is replaced.
     *
     * @return the files whose content changed, in the order of their first reference
     * @throws TagReferenceException when a reference does not match exactly once, or a file cannot be read or written. No file has changed then: a write
     *     that failed half way puts back the files it already wrote, and the message lists those it could not put back.
     */
    public static List<Path> write(List<TagReference> references, String tag)
    {
        return write(references, tag, TagReferences::replace);
    }

    /** {@link #write(List, String)} with another way to replace a file, so a test can make a write fail after the check. */
    static List<Path> write(List<TagReference> references, String tag, FileReplacer replacer)
    {
        if (!TAG.matcher(tag).matches()) {
            throw new IllegalArgumentException("The tag '" + tag + "' is not a Docker tag: use letters, digits, '_', '.' and '-', at most 128 characters");
        }

        Plan plan = plan(references, tag);
        if (!plan.problems.isEmpty()) {
            throw new TagReferenceException(plan.problems);
        }

        List<FileContent> changed = new ArrayList<>();
        for (FileContent file : plan.files.values()) {
            if (!Arrays.equals(file.newBytes(), file.original)) {
                changed.add(file);
            }
        }

        List<FileContent> written = new ArrayList<>();
        for (FileContent file : changed) {
            try {
                replacer.replace(file.target, file.newBytes());
                written.add(file);
            } catch (IOException e) {
                throw new TagReferenceException(rollBack(written, file, e, replacer));
            }
        }
        return changed.stream().map(file -> file.path).toList();
    }

    private static List<String> rollBack(List<FileContent> written, FileContent failed, IOException cause, FileReplacer replacer)
    {
        List<String> problems = new ArrayList<>();
        problems.add(failed.path + ": cannot write the file: " + reason(cause));
        List<Path> notRestored = new ArrayList<>();
        for (FileContent file : written.reversed()) {
            try {
                replacer.replace(file.target, file.original);
            } catch (IOException e) {
                notRestored.add(file.path);
            }
        }
        if (notRestored.isEmpty()) {
            problems.add("Every file that was already written holds its old content again.");
        } else {
            for (Path path : notRestored) {
                problems.add(path + ": holds the new tag, but the old content could not be written back; restore it by hand");
            }
        }
        return problems;
    }

    /** Replaces the content of the file in one step, through a temporary file next to it, and keeps the file's permissions. */
    private static void replace(Path target, byte[] content) throws IOException
    {
        // A short name of its own, because a name derived from a long file name can exceed the file system's limit.
        Path temporary = Files.createTempFile(target.toAbsolutePath().getParent(), ".tagref-", ".tmp");
        try {
            PosixFileAttributeView posix = Files.getFileAttributeView(target, PosixFileAttributeView.class);
            if (posix != null) {
                Files.setPosixFilePermissions(temporary, posix.readAttributes().permissions());
            }
            Files.write(temporary, content);
            try {
                Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    private static Plan plan(List<TagReference> references, String tag)
    {
        Plan plan = new Plan();
        for (TagReference reference : references) {
            Pattern pattern;
            try {
                pattern = pattern(reference);
            } catch (InvalidReference e) {
                plan.problems.add(reference.describe() + ": " + e.getMessage());
                continue;
            }

            FileContent file;
            try {
                // The real path, so a file reached through a symbolic link or through "<linked directory>/.." is one file with one content.
                Path real = reference.file().toRealPath();
                file = plan.files.computeIfAbsent(real, key -> read(reference.file(), real));
            } catch (IOException e) {
                // Not kept in the files: the path without its links resolved can be the real path of another file.
                plan.problems.add(reference.describe() + ": " + (e instanceof NoSuchFileException ? "the file does not exist" : "cannot read the file: " + reason(e)));
                continue;
            }
            if (file.error != null) {
                plan.problems.add(reference.describe() + ": " + file.error);
                continue;
            }

            String content = file.content;
            Matcher matcher = pattern.matcher(content);
            int count = 0;
            int start = -1;
            int end = -1;
            while (matcher.find()) {
                if (count == 0) {
                    start = matcher.start(1);
                    end = matcher.end(1);
                }
                count++;
            }

            if (count != 1) {
                plan.problems.add(reference.describe() + ": matches " + count + " times, it must match exactly once");
            } else if (start == -1) {
                plan.problems.add(reference.describe() + ": the capture group takes no part in the match; change the regex so the capture group always matches");
            } else if (start == end) {
                plan.problems.add(reference.describe() + ": the capture group matches an empty text; write any value there, the next build replaces it");
            } else if (content.substring(start, end).contains("\n") || content.substring(start, end).contains("\r")) {
                plan.problems.add(reference.describe() + ": the capture group spans more than one line; exclude line breaks from it, for example with \\S+");
            } else {
                file.content = content.substring(0, start) + tag + content.substring(end);
            }
        }
        return plan;
    }

    private static Pattern pattern(TagReference reference)
    {
        return switch (reference) {
            case TagReference.Constant constant -> {
                if (!CONSTANT_NAME.matcher(constant.name()).matches()) {
                    throw new InvalidReference("the constant name is not an identifier");
                }
                // Not \p{javaJavaIdentifierPart}: it holds format characters, so a byte order mark right before the name would hide it.
                yield Pattern.compile("(?<![\\p{L}\\p{N}_$])" + Pattern.quote(constant.name()) + "(?:\\s*:\\s*[\\w.<>?]+)?\\s*=\\s*\"([^\"\\r\\n]*)\"");
            }
            case TagReference.Regex regex -> {
                Pattern pattern;
                try {
                    pattern = Pattern.compile(regex.regex(), Pattern.MULTILINE);
                } catch (PatternSyntaxException e) {
                    throw new InvalidReference("the regex does not compile: " + e.getDescription() + " near index " + e.getIndex());
                }
                int groups = pattern.matcher("").groupCount();
                if (groups != 1) {
                    throw new InvalidReference("the regex has " + groups + " capture groups, it must have exactly one");
                }
                yield pattern;
            }
        };
    }

    private static FileContent read(Path path, Path target)
    {
        if (Files.isDirectory(target)) {
            return FileContent.failed(path, "this is a directory, not a file");
        }
        Path directory = target.getParent();
        if (directory == null || !Files.isWritable(directory)) {
            return FileContent.failed(path, "cannot write into the directory of the file, which the write needs for a temporary file");
        }

        byte[] bytes;
        try {
            bytes = Files.readAllBytes(target);
        } catch (IOException e) {
            return FileContent.failed(path, "cannot read the file: " + reason(e));
        }

        try {
            String content = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes))
                .toString();
            return new FileContent(path, target, bytes, content, null);
        } catch (CharacterCodingException e) {
            return FileContent.failed(path, "the file is not UTF-8 text");
        }
    }

    private static String reason(IOException e)
    {
        if (e instanceof NoSuchFileException) {
            return "it does not exist";
        }
        if (e instanceof AccessDeniedException) {
            return "permission denied";
        }
        String message = e.getMessage();
        return message != null ? message : e.getClass().getSimpleName();
    }

    /** Replaces the whole content of a file. */
    @FunctionalInterface
    interface FileReplacer
    {

        void replace(Path target, byte[] content) throws IOException;
    }

    private static final class Plan
    {

        /** By real path, so every path to one file shares its content. */
        private final Map<Path, FileContent> files = new LinkedHashMap<>();

        private final List<String> problems = new ArrayList<>();
    }

    private static final class FileContent
    {

        /** The path as the reference gives it, for messages. */
        private final Path path;

        /** The file behind any symbolic link, which a write replaces, so a link stays a link. */
        private final Path target;

        private final byte[] original;

        private String content;

        private final @Nullable String error;

        private FileContent(Path path, Path target, byte[] original, String content, @Nullable String error)
        {
            this.path = path;
            this.target = target;
            this.original = original;
            this.content = content;
            this.error = error;
        }

        private static FileContent failed(Path path, String error)
        {
            return new FileContent(path, path, new byte[0], "", error);
        }

        private byte[] newBytes()
        {
            return content.getBytes(StandardCharsets.UTF_8);
        }
    }

    private static final class InvalidReference extends RuntimeException
    {

        @Serial
        private static final long serialVersionUID = 1L;

        private InvalidReference(String message)
        {
            super(message);
        }
    }
}
