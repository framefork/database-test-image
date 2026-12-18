package org.framefork.database.test.image.internal.image;

import java.nio.file.Path;
import java.util.List;
import org.framefork.database.test.image.internal.connection.Engine;
import org.jspecify.annotations.Nullable;

/**
 * How the image of one configuration is built.
 *
 * @param engine the engine of the image's databases
 * @param base the base image, pinned to an exact version, as the tag hashes this text and not the image behind it; null with {@link #dockerfile()}
 * @param dockerfile a Dockerfile whose last stage is the base, which must keep the official entrypoint at {@code /usr/local/bin/docker-entrypoint.sh};
 *     null with {@link #base()}
 * @param platforms the platforms of a pushed image, which the Dockerfile names, so a change gives a new tag
 * @param bake how the image holds the database
 * @param credentials the accounts the image creates
 * @param before SQL files that run before the schema, at most ten
 * @param after SQL files that run after the schema, the rows and the triggers, at most ten
 */
public record ImageSpec(Engine engine, @Nullable String base, @Nullable Path dockerfile, List<String> platforms, BakeMode bake, ImageCredentials credentials,
    List<Path> before, List<Path> after)
{

    /** The most {@code before} and the most {@code after} files, as their names take the numbers 00 to 09 and 90 to 99. */
    public static final int MAX_EXTRA_FILES = 10;

    public ImageSpec
    {
        platforms = List.copyOf(platforms);
        before = List.copyOf(before);
        after = List.copyOf(after);
        if ((base == null) == (dockerfile == null)) {
            throw new IllegalArgumentException("An image needs exactly one of a base image and a Dockerfile");
        }
        if (platforms.isEmpty()) {
            throw new IllegalArgumentException("An image needs at least one platform");
        }
        if (engine == Engine.MYSQL && credentials.user().equals("root")) {
            throw new IllegalArgumentException("The MySQL image cannot create the user root; name another user, and set the root password with rootPassword");
        }
    }
}
