package org.framefork.database.test.image.manifest;

import java.io.Serial;
import java.io.Serializable;

/**
 * The image the manifest describes.
 *
 * @param repository the image repository with its registry host, without a tag, such as {@code registry.example.com/team/shop-mysql}
 * @param tag the tag of the build that wrote the manifest
 */
public record Image(String repository, String tag) implements Serializable
{

    @Serial
    private static final long serialVersionUID = 1L;

    /** @throws ManifestException when a component is missing */
    public Image
    {
        Required.value(repository, "image.repository");
        Required.value(tag, "image.tag");
    }

    /** The reference to pull or start, {@code repository:tag}. */
    public String reference()
    {
        return repository + ":" + tag;
    }
}
