package org.framefork.database.test.image;

import java.io.File;
import java.util.List;

/**
 * What a build did.
 *
 * @param repository the repository without a tag
 * @param tag {@code <yyyyMMddHHmm>-<content hash>}; an earlier tag when an image with the same content existed
 * @param reused whether an image with the same content existed, so nothing was built
 * @param updatedReferences the reference files whose content changed
 * @param archivedMigrations the migrations the archive rules moved
 */
public record BuildResult(String repository, String tag, boolean reused, List<File> updatedReferences, List<ArchivedMigration> archivedMigrations)
{

    public BuildResult
    {
        updatedReferences = List.copyOf(updatedReferences);
        archivedMigrations = List.copyOf(archivedMigrations);
    }

    /** {@code <repository>:<tag>}. */
    public String image()
    {
        return repository + ":" + tag;
    }
}
