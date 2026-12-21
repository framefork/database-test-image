package org.framefork.database.test.image.manifest.internal;

import java.io.Serial;

/** None of the JSON libraries that {@link JsonDocuments} supports is on the class path. */
public final class NoJsonLibraryException extends RuntimeException
{

    @Serial
    private static final long serialVersionUID = 1L;

    NoJsonLibraryException()
    {
        super("No JSON library is on the class path; add one of " + String.join(", ", JsonDocuments.supportedArtifacts()));
    }
}
