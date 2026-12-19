package org.framefork.database.test.image.internal.reference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.Set;
import org.framefork.database.test.image.internal.reference.TagReference.Constant;
import org.framefork.database.test.image.internal.reference.TagReference.Regex;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class TagReferencesTest
{

    private static final String NEW_TAG = "202612180930-0123456789ab";

    private static final FileTime OLD_TIME = FileTime.fromMillis(1_000_000_000_000L);

    @TempDir
    Path dir;

    @Test
    void replacesTheValueOfAConstant() throws IOException
    {
        Path file = write("IntegrationTestBase.java", """
            class IntegrationTestBase
            {
                private static final String OTHER_MYSQL_IMAGE_TAG = "keep";
                private static final String MYSQL_IMAGE_TAG = "202601010000-aaaaaaaaaaaa";
            }
            """);

        List<Path> changed = TagReferences.write(List.of(new Constant(file, "MYSQL_IMAGE_TAG")), NEW_TAG);

        assertThat(changed).containsExactly(file);
        assertThat(read(file)).isEqualTo("""
            class IntegrationTestBase
            {
                private static final String OTHER_MYSQL_IMAGE_TAG = "keep";
                private static final String MYSQL_IMAGE_TAG = "202612180930-0123456789ab";
            }
            """);
    }

    @Test
    void matchesAConstantInKotlinAndPythonWithAnySpacingAroundTheEqualsSign() throws IOException
    {
        Path kotlin = write("Images.kt", "const val MYSQL_IMAGE_TAG=\"old\"\n");
        Path python = write("images.py", "MYSQL_IMAGE_TAG   =\t\"old\"  # pinned\n");

        TagReferences.write(List.of(new Constant(kotlin, "MYSQL_IMAGE_TAG"), new Constant(python, "MYSQL_IMAGE_TAG")), NEW_TAG);

        assertThat(read(kotlin)).isEqualTo("const val MYSQL_IMAGE_TAG=\"" + NEW_TAG + "\"\n");
        assertThat(read(python)).isEqualTo("MYSQL_IMAGE_TAG   =\t\"" + NEW_TAG + "\"  # pinned\n");
    }

    @Test
    void matchesAConstantWithATypeBeforeTheEqualsSign() throws IOException
    {
        Path kotlin = write("Images.kt", "const val MYSQL_IMAGE_TAG: String = \"old\"\n");
        Path nullable = write("Nullable.kt", "val MYSQL_IMAGE_TAG : kotlin.String? = \"old\"\n");
        Path python = write("images.py", "MYSQL_IMAGE_TAG: str = \"old\"\n");

        TagReferences.write(List.of(new Constant(kotlin, "MYSQL_IMAGE_TAG"), new Constant(nullable, "MYSQL_IMAGE_TAG"), new Constant(python, "MYSQL_IMAGE_TAG")), NEW_TAG);

        assertThat(read(kotlin)).isEqualTo("const val MYSQL_IMAGE_TAG: String = \"" + NEW_TAG + "\"\n");
        assertThat(read(nullable)).isEqualTo("val MYSQL_IMAGE_TAG : kotlin.String? = \"" + NEW_TAG + "\"\n");
        assertThat(read(python)).isEqualTo("MYSQL_IMAGE_TAG: str = \"" + NEW_TAG + "\"\n");
    }

    @Test
    void matchesAConstantRightAfterAByteOrderMark() throws IOException
    {
        Path file = write("images.py", "\uFEFFTAG=\"old\"\n");

        TagReferences.write(List.of(new Constant(file, "TAG")), NEW_TAG);

        assertThat(read(file)).isEqualTo("\uFEFFTAG=\"" + NEW_TAG + "\"\n");
    }

    @Test
    void matchesAConstantOnlyAsAWholeName() throws IOException
    {
        Path file = write("Names.java", """
            String OTHER_TAG = "a";
            String TAG_SUFFIX = "b";
            String $TAG = "c";
            String é_TAG = "d";
            boolean same = TAG == "e";
            String TAG = "f";
            """);

        TagReferences.write(List.of(new Constant(file, "TAG")), NEW_TAG);

        assertThat(read(file)).isEqualTo("""
            String OTHER_TAG = "a";
            String TAG_SUFFIX = "b";
            String $TAG = "c";
            String é_TAG = "d";
            boolean same = TAG == "e";
            String TAG = "202612180930-0123456789ab";
            """);
    }

    @Test
    void aConstantValueStaysOnOneLine() throws IOException
    {
        Path file = write("Broken.java", "String TAG = \"a\nb\";\n");

        assertThat(TagReferences.check(List.of(new Constant(file, "TAG")))).containsExactly(file + ": constant TAG: matches 0 times, it must match exactly once");
    }

    @Test
    void replacesTheCaptureOfARegexWithLineAnchors() throws IOException
    {
        Path file = write("compose.yaml", """
            services:
              mysql:
                image: registry.example.com/team/shop-mysql:202601010000-aaaaaaaaaaaa
              other:
                image: registry.example.com/team/other-mysql:keep
            """);

        TagReferences.write(List.of(new Regex(file, "^\\s+image: registry\\.example\\.com/team/shop-mysql:(\\S+)$")), NEW_TAG);

        assertThat(read(file)).isEqualTo("""
            services:
              mysql:
                image: registry.example.com/team/shop-mysql:202612180930-0123456789ab
              other:
                image: registry.example.com/team/other-mysql:keep
            """);
    }

    @Test
    void replacesOnlyTheCaptureOfARegexThatMatchesMore() throws IOException
    {
        Path file = write("test.properties", "db.image=registry.example.com/x-mysql:old\nother=1\n");

        TagReferences.write(List.of(new Regex(file, "^db\\.image=.*:(.+)$")), NEW_TAG);

        assertThat(read(file)).isEqualTo("db.image=registry.example.com/x-mysql:" + NEW_TAG + "\nother=1\n");
    }

    @Test
    void aCaptureOverALineBreakFails() throws IOException
    {
        Path file = write("test.properties", "db.image=registry.example.com/x-mysql:old\r\nother=1\n");

        assertThat(TagReferences.check(List.of(new Regex(file, "^db\\.image=.*:([^:]+)$"), new Regex(file, "(old\r)"))))
            .containsExactly(
                file + ": regex ^db\\.image=.*:([^:]+)$: the capture group spans more than one line; exclude line breaks from it, for example with \\S+",
                file + ": regex (old\r): the capture group spans more than one line; exclude line breaks from it, for example with \\S+");
    }

    @Test
    void reportsTheMatchCount() throws IOException
    {
        Path file = write("compose.yaml", "image: a:1\nimage: a:2\n");

        assertThat(TagReferences.check(List.of(new Regex(file, "^image: a:(\\S+)$"), new Regex(file, "^image: b:(\\S+)$"), new Constant(file, "TAG"))))
            .containsExactly(
                file + ": regex ^image: a:(\\S+)$: matches 2 times, it must match exactly once",
                file + ": regex ^image: b:(\\S+)$: matches 0 times, it must match exactly once",
                file + ": constant TAG: matches 0 times, it must match exactly once");
    }

    @Test
    void aRegexNeedsExactlyOneCaptureGroup() throws IOException
    {
        Path file = write("compose.yaml", "image: a:1\n");

        assertThat(TagReferences.check(List.of(
            new Regex(file, "^image: a:\\S+$"),
            new Regex(file, "^(image): a:(\\S+)$"),
            new Regex(file, "^(?:image): a:(?<tag>\\S+)$"),
            new Regex(file, "^image: a:(\\S+$"))))
            .containsExactly(
                file + ": regex ^image: a:\\S+$: the regex has 0 capture groups, it must have exactly one",
                file + ": regex ^(image): a:(\\S+)$: the regex has 2 capture groups, it must have exactly one",
                file + ": regex ^image: a:(\\S+$: the regex does not compile: Unclosed group near index 15");
    }

    @Test
    void anOptionalOrEmptyCaptureFails() throws IOException
    {
        Path file = write("compose.yaml", "image: a\nTAG = \"\"\n");

        assertThat(TagReferences.check(List.of(new Regex(file, "^image: a(:\\S+)?$"), new Regex(file, "^image: a(\\S*)$"), new Constant(file, "TAG"))))
            .containsExactly(
                file + ": regex ^image: a(:\\S+)?$: the capture group takes no part in the match; change the regex so the capture group always matches",
                file + ": regex ^image: a(\\S*)$: the capture group matches an empty text; write any value there, the next build replaces it",
                file + ": constant TAG: the capture group matches an empty text; write any value there, the next build replaces it");
    }

    @Test
    void anInvalidConstantNameFails() throws IOException
    {
        Path file = write("a.java", "TAG = \"x\";\n");

        assertThat(TagReferences.check(List.of(new Constant(file, "MY TAG"), new Constant(file, "")))).containsExactly(
            file + ": constant MY TAG: the constant name is not an identifier",
            file + ": constant : the constant name is not an identifier");
    }

    @Test
    void referencesToOneFileApplyInOrderOnTheSameContent() throws IOException
    {
        Path file = write("Images.java", "String MYSQL_TAG = \"old\";\nString POSTGRES_TAG = \"old\";\n");

        List<Path> changed = TagReferences.write(List.of(
            new Constant(file, "MYSQL_TAG"),
            new Regex(dir.resolve("./Images.java"), "POSTGRES_TAG = \"(old)\""),
            new Regex(file, "^String (MYSQL)_TAG")), NEW_TAG);

        assertThat(changed).containsExactly(file);
        assertThat(read(file)).isEqualTo("String " + NEW_TAG + "_TAG = \"" + NEW_TAG + "\";\nString POSTGRES_TAG = \"" + NEW_TAG + "\";\n");
    }

    @Test
    void aLaterReferenceSeesTheChangeOfAnEarlierOne() throws IOException
    {
        Path file = write("Images.java", "String TAG = \"old\";\n");

        assertThatThrownBy(() -> TagReferences.write(List.of(new Constant(file, "TAG"), new Regex(file, "TAG = \"(old)\"")), NEW_TAG))
            .isInstanceOf(TagReferenceException.class)
            .hasMessage(file + ": regex TAG = \"(old)\": matches 0 times, it must match exactly once");
        assertThat(read(file)).isEqualTo("String TAG = \"old\";\n");
    }

    @Test
    void writesNoFileWhenAnyReferenceFails() throws IOException
    {
        Path first = write("First.java", "String TAG = \"old\";\n");
        Path second = write("Second.java", "String TAG = \"old\";\n");
        Path missing = dir.resolve("Missing.java");

        assertThatThrownBy(() -> TagReferences.write(List.of(
            new Constant(first, "TAG"),
            new Constant(second, "OTHER"),
            new Constant(missing, "TAG"),
            new Constant(first, "TAG")), NEW_TAG))
            .isInstanceOfSatisfying(TagReferenceException.class, e -> assertThat(e.problems()).containsExactly(
                second + ": constant OTHER: matches 0 times, it must match exactly once",
                missing + ": constant TAG: the file does not exist"));

        assertUntouched(first, "String TAG = \"old\";\n");
        assertUntouched(second, "String TAG = \"old\";\n");
        assertThat(missing).doesNotExist();
    }

    @Test
    void checkWritesNothing() throws IOException
    {
        Path file = write("Images.java", "String TAG = \"old\";\n");

        assertThat(TagReferences.check(List.of(new Constant(file, "TAG")))).isEmpty();

        assertUntouched(file, "String TAG = \"old\";\n");
        try (var entries = Files.list(dir)) {
            assertThat(entries).containsExactly(file);
        }
    }

    @Test
    void theSameTagChangesNoFile() throws IOException
    {
        Path same = write("Same.java", "String TAG = \"" + NEW_TAG + "\";\n");
        Path other = write("Other.java", "String TAG = \"old\";\n");

        List<Path> changed = TagReferences.write(List.of(new Constant(same, "TAG"), new Constant(other, "TAG")), NEW_TAG);

        assertThat(changed).containsExactly(other);
        assertUntouched(same, "String TAG = \"" + NEW_TAG + "\";\n");
    }

    @Test
    void keepsLineEndingsByteOrderMarkAndOtherText() throws IOException
    {
        byte[] bom = {(byte) 0xEF, (byte) 0xBB, (byte) 0xBF};
        String before = "// Žluťoučký kůň 🐎\r\nString TAG = \"old\";\r\nString NOTE = \"ünïcödé\";\rlast line without newline";
        Path file = dir.resolve("Windows.java");
        Files.write(file, concat(bom, before.getBytes(StandardCharsets.UTF_8)));

        TagReferences.write(List.of(new Constant(file, "TAG"), new Regex(file, "^String NOTE = \"([^\"]+)\";$")), NEW_TAG);

        String after = "// Žluťoučký kůň 🐎\r\nString TAG = \"" + NEW_TAG + "\";\r\nString NOTE = \"" + NEW_TAG + "\";\rlast line without newline";
        assertThat(Files.readAllBytes(file)).isEqualTo(concat(bom, after.getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void aLineAnchorDoesNotTakeTheCarriageReturn() throws IOException
    {
        Path file = write("compose.yaml", "image: a:old\r\nnext: 1\r\n");

        TagReferences.write(List.of(new Regex(file, "^image: a:(.+)$")), NEW_TAG);

        assertThat(read(file)).isEqualTo("image: a:" + NEW_TAG + "\r\nnext: 1\r\n");
    }

    @Test
    void refusesAFileThatIsNotUtf8() throws IOException
    {
        Path file = dir.resolve("Latin1.java");
        byte[] content = "// caf\u00e9\nString TAG = \"old\";\n".getBytes(StandardCharsets.ISO_8859_1);
        Files.write(file, content);

        assertThat(TagReferences.check(List.of(new Constant(file, "TAG")))).containsExactly(file + ": constant TAG: the file is not UTF-8 text");
        assertThatThrownBy(() -> TagReferences.write(List.of(new Constant(file, "TAG")), NEW_TAG)).isInstanceOf(TagReferenceException.class);
        assertThat(Files.readAllBytes(file)).isEqualTo(content);
    }

    @Test
    void writesThroughASymbolicLinkAndKeepsTheLink() throws IOException
    {
        Path target = write("Real.java", "String TAG = \"old\";\n");
        Path link = Files.createSymbolicLink(dir.resolve("Link.java"), target.getFileName());

        List<Path> changed = TagReferences.write(List.of(new Constant(link, "TAG")), NEW_TAG);

        assertThat(changed).containsExactly(link);
        assertThat(Files.isSymbolicLink(link)).isTrue();
        assertThat(read(target)).isEqualTo("String TAG = \"" + NEW_TAG + "\";\n");
    }

    @Test
    void aLinkAndADirectPathToOneFileShareItsContent() throws IOException
    {
        Path target = write("Real.java", "String MYSQL_TAG = \"old\";\nString POSTGRES_TAG = \"old\";\n");
        Path link = Files.createSymbolicLink(dir.resolve("Link.java"), target.getFileName());

        List<Path> changed = TagReferences.write(List.of(new Constant(link, "MYSQL_TAG"), new Constant(target, "POSTGRES_TAG")), NEW_TAG);

        assertThat(changed).containsExactly(link);
        assertThat(read(target)).isEqualTo("String MYSQL_TAG = \"" + NEW_TAG + "\";\nString POSTGRES_TAG = \"" + NEW_TAG + "\";\n");
    }

    @Test
    void aMissingFileNeverStandsInForAnExistingOneOfTheSameNormalizedPath() throws IOException
    {
        Files.createDirectories(dir.resolve("real/nested"));
        Path existing = write("Images.java", "String TAG = \"old\";\n");
        Files.createSymbolicLink(dir.resolve("linked"), dir.resolve("real/nested"));
        Path missing = dir.resolve("linked/../Images.java");

        assertThat(TagReferences.check(List.of(new Constant(missing, "TAG"), new Constant(existing, "TAG"))))
            .containsExactly(missing + ": constant TAG: the file does not exist");
        assertThat(TagReferences.check(List.of(new Constant(existing, "TAG"), new Constant(missing, "TAG"))))
            .containsExactly(missing + ": constant TAG: the file does not exist");
        assertThatThrownBy(() -> TagReferences.write(List.of(new Constant(existing, "TAG"), new Constant(missing, "TAG")), NEW_TAG))
            .isInstanceOfSatisfying(TagReferenceException.class, e -> assertThat(e.problems()).containsExactly(missing + ": constant TAG: the file does not exist"));
        assertUntouched(existing, "String TAG = \"old\";\n");
    }

    @Test
    void aPathUpFromALinkedDirectoryNamesTheFileTheSystemResolves() throws IOException
    {
        Files.createDirectories(dir.resolve("real/nested"));
        Path inner = write("real/Images.java", "String TAG = \"inner\";\n");
        Path outer = write("Images.java", "String TAG = \"outer\";\n");
        Files.createSymbolicLink(dir.resolve("linked"), dir.resolve("real/nested"));
        Path throughLink = dir.resolve("linked/../Images.java");

        List<Path> changed = TagReferences.write(List.of(new Constant(throughLink, "TAG"), new Constant(outer, "TAG")), NEW_TAG);

        assertThat(changed).containsExactly(throughLink, outer);
        assertThat(read(inner)).isEqualTo("String TAG = \"" + NEW_TAG + "\";\n");
        assertThat(read(outer)).isEqualTo("String TAG = \"" + NEW_TAG + "\";\n");
    }

    @Test
    void keepsThePermissionsOfTheFile() throws IOException
    {
        assumeTrue(FileSystems.getDefault().supportedFileAttributeViews().contains("posix"));
        Path file = write("run.sh", "TAG = \"old\"\n");
        Set<PosixFilePermission> permissions = PosixFilePermissions.fromString("rwxr-x---");
        Files.setPosixFilePermissions(file, permissions);

        TagReferences.write(List.of(new Constant(file, "TAG")), NEW_TAG);

        assertThat(Files.getPosixFilePermissions(file)).isEqualTo(permissions);
        try (var entries = Files.list(dir)) {
            assertThat(entries).containsExactly(file);
        }
    }

    @Test
    void putsBackTheWrittenFilesWhenALaterWriteFails() throws IOException
    {
        Path first = write("First.java", "String TAG = \"old\";\n");
        Path second = write("Second.java", "String TAG = \"old\";\n");
        Path failing = second.toRealPath();

        assertThatThrownBy(() -> TagReferences.write(List.of(new Constant(first, "TAG"), new Constant(second, "TAG")), NEW_TAG, (target, content) -> {
            if (target.equals(failing)) {
                throw new IOException("No space left on device");
            }
            Files.write(target, content);
        }))
            .isInstanceOfSatisfying(TagReferenceException.class, e -> assertThat(e.problems()).containsExactly(
                second + ": cannot write the file: No space left on device",
                "Every file that was already written holds its old content again."));

        assertThat(read(first)).isEqualTo("String TAG = \"old\";\n");
        assertUntouched(second, "String TAG = \"old\";\n");
    }

    @Test
    void namesTheFilesThatCouldNotBePutBack() throws IOException
    {
        Path first = write("First.java", "String TAG = \"old\";\n");
        Path second = write("Second.java", "String TAG = \"old\";\n");
        Path third = write("Third.java", "String TAG = \"old\";\n");
        Path firstReal = first.toRealPath();
        Path thirdReal = third.toRealPath();

        assertThatThrownBy(() -> TagReferences.write(List.of(new Constant(first, "TAG"), new Constant(second, "TAG"), new Constant(third, "TAG")), NEW_TAG,
            (target, content) -> {
                if (target.equals(thirdReal) || (target.equals(firstReal) && new String(content, StandardCharsets.UTF_8).contains("old"))) {
                    throw new IOException("Read-only file system");
                }
                Files.write(target, content);
            }))
            .isInstanceOfSatisfying(TagReferenceException.class, e -> assertThat(e.problems()).containsExactly(
                third + ": cannot write the file: Read-only file system",
                first + ": holds the new tag, but the old content could not be written back; restore it by hand"));

        assertThat(read(first)).isEqualTo("String TAG = \"" + NEW_TAG + "\";\n");
        assertThat(read(second)).isEqualTo("String TAG = \"old\";\n");
        assertUntouched(third, "String TAG = \"old\";\n");
    }

    @Test
    void checkReportsAFileInADirectoryItCannotWriteInto() throws IOException
    {
        assumeTrue(FileSystems.getDefault().supportedFileAttributeViews().contains("posix"));
        Path locked = Files.createDirectory(dir.resolve("locked"));
        Path file = write("locked/Images.java", "String TAG = \"old\";\n");
        Set<PosixFilePermission> open = Files.getPosixFilePermissions(locked);
        Files.setPosixFilePermissions(locked, PosixFilePermissions.fromString("r-x------"));
        try {
            assumeTrue(!Files.isWritable(locked), "the user can write into a read-only directory, as root can");

            assertThat(TagReferences.check(List.of(new Constant(file, "TAG"))))
                .containsExactly(file + ": constant TAG: cannot write into the directory of the file, which the write needs for a temporary file");
            assertThatThrownBy(() -> TagReferences.write(List.of(new Constant(file, "TAG")), NEW_TAG)).isInstanceOf(TagReferenceException.class);
        } finally {
            Files.setPosixFilePermissions(locked, open);
        }
        assertUntouched(file, "String TAG = \"old\";\n");
    }

    @Test
    void aDirectoryIsNoReferenceFile() throws IOException
    {
        Path directory = Files.createDirectory(dir.resolve("Images.java"));

        assertThat(TagReferences.check(List.of(new Constant(directory, "TAG")))).containsExactly(directory + ": constant TAG: this is a directory, not a file");
    }

    @Test
    void writesAFileWithTheLongestNameTheFileSystemAllows() throws IOException
    {
        Path file = write("a".repeat(250) + ".java", "String TAG = \"old\";\n");

        TagReferences.write(List.of(new Constant(file, "TAG")), NEW_TAG);

        assertThat(read(file)).isEqualTo("String TAG = \"" + NEW_TAG + "\";\n");
    }

    @Test
    void refusesATagThatDockerRefuses()
    {
        assertThatThrownBy(() -> TagReferences.write(List.of(), "a\"b"))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessage("The tag 'a\"b' is not a Docker tag: use letters, digits, '_', '.' and '-', at most 128 characters");
        assertThatThrownBy(() -> TagReferences.write(List.of(), "-leading-dash")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> TagReferences.write(List.of(), "a".repeat(129))).isInstanceOf(IllegalArgumentException.class);
        assertThat(TagReferences.write(List.of(), "a".repeat(128))).isEmpty();
    }

    private Path write(String name, String content) throws IOException
    {
        Path file = dir.resolve(name);
        Files.writeString(file, content);
        Files.setLastModifiedTime(file, OLD_TIME);
        return file;
    }

    private static String read(Path file) throws IOException
    {
        return Files.readString(file);
    }

    private static void assertUntouched(Path file, String content) throws IOException
    {
        assertThat(read(file)).isEqualTo(content);
        assertThat(Files.getLastModifiedTime(file)).isEqualTo(OLD_TIME);
    }

    private static byte[] concat(byte[] first, byte[] second)
    {
        byte[] result = new byte[first.length + second.length];
        System.arraycopy(first, 0, result, 0, first.length);
        System.arraycopy(second, 0, result, first.length, second.length);
        return result;
    }
}
