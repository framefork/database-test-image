package org.framefork.database.test.image.internal.archive;

import java.io.IOException;
import java.nio.file.AccessDeniedException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import org.jspecify.annotations.Nullable;

/**
 * Makes the moves of an {@link ArchivePlan}, or none of them.
 *
 * <p>It creates the missing target folders and moves the files in plan order, never over an existing file. When a move fails, or the thread is interrupted
 * between two moves, it moves every file back in reverse order and removes the folders it created, if they are empty.
 */
public final class ArchiveExecutor
{

    private ArchiveExecutor()
    {
    }

    /**
     * Moves the files of the plan.
     *
     * @param log receives {@code Moved <from> -> <to>} for each file once every move succeeded
     * @throws ArchiveException when a move failed. The files that were moved are back in place then, or the message names those to move back by hand.
     * @throws InterruptedException when the thread was interrupted, after every file went back. When some could not go back, an {@link ArchiveException}
     *     names them instead, and the thread stays interrupted.
     */
    public static void execute(ArchivePlan plan, Consumer<String> log) throws InterruptedException
    {
        execute(plan, log, (from, to) -> Files.move(from, to));
    }

    /** {@link #execute(ArchivePlan, Consumer)} with another way to move a file, so a test can make a move fail. */
    static void execute(ArchivePlan plan, Consumer<String> log, FileMover mover) throws InterruptedException
    {
        List<ArchivePlan.Move> done = new ArrayList<>();
        List<Path> createdFolders = new ArrayList<>();
        for (ArchivePlan.Move move : plan.moves()) {
            if (Thread.interrupted()) {
                List<String> notRestored = rollBack(done, createdFolders, mover);
                if (notRestored.isEmpty()) {
                    throw new InterruptedException("Archiving was interrupted; every file that was already moved is back in place");
                }
                Thread.currentThread().interrupt();
                List<String> problems = new ArrayList<>(List.of("Archiving was interrupted."));
                problems.addAll(notRestored);
                throw new ArchiveException(problems);
            }
            Path parent = move.to().getParent();
            String folderProblem = parent == null ? null : createFolders(parent, createdFolders);
            if (folderProblem != null) {
                throw failure(folderProblem, done, createdFolders, mover);
            }
            try {
                mover.move(move.from(), move.to());
                done.add(move);
            } catch (IOException | RuntimeException e) {
                throw failure("Cannot move " + move.from() + " -> " + move.to() + ": " + reason(e), done, createdFolders, mover);
            }
        }
        for (ArchivePlan.Move move : done) {
            log.accept("Moved " + move.from() + " -> " + move.to());
        }
    }

    /** Rolls back and returns the exception that names the problem, then either the files to move back by hand or that every file is back. */
    private static ArchiveException failure(String problem, List<ArchivePlan.Move> done, List<Path> createdFolders, FileMover mover)
    {
        List<String> problems = new ArrayList<>(List.of(problem));
        List<String> notRestored = rollBack(done, createdFolders, mover);
        if (notRestored.isEmpty()) {
            problems.add("Every file that was already moved is back in place.");
        } else {
            problems.addAll(notRestored);
        }
        return new ArchiveException(problems);
    }

    /**
     * Creates a folder and its missing parents, and records each folder it created, parents first.
     *
     * @return null, or the problem that names the folder it could not create
     */
    private static @Nullable String createFolders(Path folder, List<Path> created)
    {
        List<Path> missing = new ArrayList<>();
        for (Path current = folder; current != null && !Files.isDirectory(current); current = current.getParent()) {
            missing.addFirst(current);
        }
        for (Path path : missing) {
            try {
                Files.createDirectory(path);
            } catch (IOException | RuntimeException e) {
                return "Cannot create the folder " + path + ": " + reason(e);
            }
            created.add(path);
        }
        return null;
    }

    /** Moves the files back in reverse order and removes the created folders that are empty. Returns a line per file that could not go back. */
    private static List<String> rollBack(List<ArchivePlan.Move> done, List<Path> createdFolders, FileMover mover)
    {
        List<String> notRestored = new ArrayList<>();
        for (ArchivePlan.Move move : done.reversed()) {
            try {
                mover.move(move.to(), move.from());
            } catch (IOException | RuntimeException e) {
                notRestored.add(move.to() + ": could not be moved back to " + move.from() + " (" + reason(e) + "); move it by hand");
            }
        }
        for (Path folder : createdFolders.reversed()) {
            try {
                Files.deleteIfExists(folder);
            } catch (IOException e) {
                // Not empty, because a file could not go back: the folder stays, and the message names the file.
            }
        }
        return notRestored;
    }

    private static String reason(Exception e)
    {
        if (e instanceof FileAlreadyExistsException) {
            return "a file of that name is there already";
        }
        if (e instanceof NoSuchFileException) {
            return "the file does not exist";
        }
        if (e instanceof AccessDeniedException) {
            return "permission denied";
        }
        String message = e.getMessage();
        return message != null ? message : e.getClass().getSimpleName();
    }

    /** Moves one file, failing when the target exists. */
    @FunctionalInterface
    interface FileMover
    {

        void move(Path from, Path to) throws IOException;
    }
}
