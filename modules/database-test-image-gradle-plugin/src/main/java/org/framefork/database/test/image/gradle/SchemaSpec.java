package org.framefork.database.test.image.gradle;

import java.util.List;
import org.gradle.api.provider.ListProperty;
import org.gradle.api.provider.SetProperty;

/** {@code schema { }} of a database: the selection of its objects. */
public abstract class SchemaSpec
{

    /** Names or globs ({@code *}, {@code ?}, {@code [...]}) of the tables and views to copy; at least one. */
    public abstract ListProperty<String> getIncludes();

    /** Globs of the tables and views to leave out; a literal include beats them. */
    public abstract ListProperty<String> getExcludes();

    /** The object kinds to copy, such as {@code TABLE}, {@code VIEW} or {@code FUNCTION}; every kind but {@code EVENT} by default. */
    public abstract SetProperty<String> getKinds();

    public void include(String... patterns)
    {
        getIncludes().addAll(List.of(patterns));
    }

    public void exclude(String... patterns)
    {
        getExcludes().addAll(List.of(patterns));
    }
}
