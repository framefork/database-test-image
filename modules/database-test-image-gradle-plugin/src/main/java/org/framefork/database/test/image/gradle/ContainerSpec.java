package org.framefork.database.test.image.gradle;

import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.ListProperty;
import org.gradle.api.provider.Property;

/** {@code image { }} of an image: where it goes and what it starts from. */
public abstract class ContainerSpec
{

    /** The repository without a tag, such as {@code registry.example.com/team/shop-mysql}. */
    public abstract Property<String> getRepository();

    /** The base image, pinned to an exact version, such as {@code mysql:8.4.10}; exactly one of this and {@link #getDockerfile()}. */
    public abstract Property<String> getBase();

    /** A Dockerfile whose stages are the base. */
    public abstract RegularFileProperty getDockerfile();

    /** The platforms of a pushed image; {@code linux/amd64} and {@code linux/arm64} by default. */
    public abstract ListProperty<String> getPlatforms();
}
