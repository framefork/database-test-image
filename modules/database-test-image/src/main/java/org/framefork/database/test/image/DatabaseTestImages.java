package org.framefork.database.test.image;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.Callable;
import org.framefork.database.test.image.internal.archive.ArchivePlan;
import org.framefork.database.test.image.internal.connection.GoogleCredentialsIdentity;
import org.framefork.database.test.image.internal.flow.TestImageFlow;
import org.framefork.database.test.image.internal.image.DockerCli;
import org.framefork.database.test.image.internal.schema.BuildLog;

/**
 * Builds, validates and archives one image of a {@link TestImagesConfiguration}.
 *
 * <p>A build reads the production schema, the migration history and the data tables through read-only sessions, writes the working directory, and builds an
 * image whose tag holds the hash of its content, unless an image with the same content exists. Then it writes the tag into the reference files, and moves
 * the migrations that the archive rules select. It checks everything it can before it reads production, and changes no reference file and no migration
 * when a step before fails.
 *
 * <p>Every operation is safe to cancel by interrupting its thread. A running {@code docker} program is stopped, and archive moves are rolled back; the
 * operation then throws {@link InterruptedException}.
 */
public final class DatabaseTestImages
{

    private DatabaseTestImages()
    {
    }

    /**
     * Checks the image without production and without Docker: the configuration, the files it names, the references, the archive folders, and whether the
     * committed part of the working directory is what a build would write. The tables a pattern matches are not checked, because that needs production.
     *
     * @param log receives the warnings, and one line that confirms a valid image with the tag that its references hold
     * @return one line per problem; empty when the image is valid
     */
    public static List<String> validate(TestImagesConfiguration configuration, String image, TestImageLog log)
    {
        return validate(configuration, image, log, "DatabaseTestImages.build for the image " + image);
    }

    /**
     * {@link #validate(TestImagesConfiguration, String, TestImageLog)}, for a caller that builds the image with a command of its own, such as a build tool's
     * task.
     *
     * @param buildCommand what builds the image, named when the working directory holds no earlier build, for example {@code buildShopTestImage}
     */
    public static List<String> validate(TestImagesConfiguration configuration, String image, TestImageLog log, String buildCommand)
    {
        try {
            return TestImageFlow.validate(configuration, image, buildCommand, buildLog(log));
        } catch (TestImageException e) {
            throw e;
        } catch (RuntimeException e) {
            throw failure(e);
        }
    }

    /**
     * Builds the image, or reuses an existing image with the same content, then writes the tag into the references and moves the migrations.
     *
     * @param push whether to push the image for every platform; when false, it is loaded into the local Docker for the platform of the Docker server
     * @throws TestImageException with one line per problem
     * @throws InterruptedException when the thread was interrupted
     */
    public static BuildResult build(TestImagesConfiguration configuration, String image, boolean push, RunOptions options) throws InterruptedException
    {
        TestImageFlow.Outcome outcome = run(() -> TestImageFlow.build(configuration, image, push, context(options)));
        return new BuildResult(outcome.repository(), outcome.tag(), outcome.reused(), outcome.updatedReferences().stream().map(path -> path.toFile()).toList(),
            migrations(outcome.moves()));
    }

    /**
     * Moves the migrations that the archive rules select; builds nothing and changes no reference.
     *
     * @return the moved migrations
     * @throws TestImageException with one line per problem, also when the image has no archive rules
     * @throws InterruptedException when the thread was interrupted; every moved file is back in place then
     */
    public static List<ArchivedMigration> archive(TestImagesConfiguration configuration, String image, RunOptions options) throws InterruptedException
    {
        return migrations(run(() -> TestImageFlow.archive(configuration, image, context(options))));
    }

    private static TestImageFlow.Context context(RunOptions options)
    {
        RunOptions.Docker docker = options.docker();
        TestImageLog log = options.log();
        // This process's environment, not Docker's: the Cloud SQL connector reads the application default credentials from it too.
        return new TestImageFlow.Context(options.passwords(), options.driverClassLoader(), new DockerCli(docker.executable(), docker.environment()),
            null, options.clock().instant(), buildLog(log), log::output, GoogleCredentialsIdentity.of(System.getenv()));
    }

    private static List<ArchivedMigration> migrations(List<ArchivePlan.Move> moves)
    {
        return moves.stream().map(move -> new ArchivedMigration(move.from().toFile(), move.to().toFile())).toList();
    }

    private static BuildLog buildLog(TestImageLog log)
    {
        Objects.requireNonNull(log, "log");
        return new BuildLog()
        {
            @Override
            public void info(String message)
            {
                log.info(message);
            }

            @Override
            public void warn(String message)
            {
                log.warn(message);
            }
        };
    }

    /**
     * Runs an operation and reports its failures as {@link TestImageException}, so no internal type leaves the library. A failure that left the thread
     * interrupted, such as a stopped {@code docker} program, becomes an {@link InterruptedException}.
     */
    private static <T> T run(Callable<T> operation) throws InterruptedException
    {
        try {
            return operation.call();
        } catch (InterruptedException e) {
            throw e;
        } catch (TestImageException e) {
            throw interruptedOr(e);
        } catch (RuntimeException e) {
            throw interruptedOr(failure(e));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static TestImageException failure(RuntimeException e)
    {
        List<String> lines = Objects.requireNonNullElse(e.getMessage(), "").lines().toList();
        return new TestImageException(lines.isEmpty() ? List.of(e.toString()) : lines, e);
    }

    private static TestImageException interruptedOr(TestImageException failure) throws InterruptedException
    {
        if (Thread.interrupted()) {
            InterruptedException interrupted = new InterruptedException(failure.getMessage());
            interrupted.initCause(failure);
            throw interrupted;
        }
        return failure;
    }
}
