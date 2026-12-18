package org.framefork.database.test.image.gradle;

import org.gradle.api.Action;
import org.gradle.api.Named;
import org.gradle.api.NamedDomainObjectContainer;
import org.gradle.api.file.ConfigurableFileCollection;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Nested;

/**
 * One image, in {@code images { register("name") { } }}. The name matches {@code [a-z][A-Za-z0-9]*}, because the task names hold it:
 * {@code build<Name>TestImage}, {@code validate<Name>TestImage} and {@code archive<Name>Migrations}.
 */
public abstract class ImageSpec implements Named
{

    @Override
    public abstract String getName();

    /** The MySQL databases or PostgreSQL schemas of the image, all from connections of one engine. The scripts list them sorted by name. */
    public abstract NamedDomainObjectContainer<DatabaseSpec> getDatabases();

    public void databases(Action<? super NamedDomainObjectContainer<DatabaseSpec>> action)
    {
        action.execute(getDatabases());
    }

    /** SQL files that run before the production schema, at most 10, in the order of the {@code from} calls. A directory is refused; name each file. */
    public abstract ConfigurableFileCollection getBefore();

    /** SQL files that run after the schema, the rows and the triggers, at most 10. A directory is refused; name each file. */
    public abstract ConfigurableFileCollection getAfter();

    @Nested
    public abstract ContainerSpec getImage();

    public void image(Action<? super ContainerSpec> action)
    {
        action.execute(getImage());
    }

    /** {@code data-dir}, the default, bakes a started data directory; {@code init-scripts} leaves the scripts to the image's first start. */
    public abstract Property<String> getBake();

    /**
     * MySQL only: {@code keep}, the default, keeps the production definers of views, routines and triggers and creates the missing accounts locked;
     * {@code rewrite} makes the credentials user the definer.
     */
    public abstract Property<String> getDefiners();

    @Nested
    public abstract CredentialsSpec getCredentials();

    public void credentials(Action<? super CredentialsSpec> action)
    {
        action.execute(getCredentials());
    }

    /** The directory the plugin owns and writes on every build; commit it. It must be empty, new, or written by an earlier build. */
    public abstract DirectoryProperty getWorkingDirectory();

    @Nested
    public abstract ReferencesSpec getReferences();

    public void references(Action<? super ReferencesSpec> action)
    {
        action.execute(getReferences());
    }

    @Nested
    public abstract ArchiveSpec getArchive();

    public void archive(Action<? super ArchiveSpec> action)
    {
        action.execute(getArchive());
    }
}
