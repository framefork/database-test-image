package org.framefork.database.test.image.gradle;

import javax.inject.Inject;
import org.framefork.database.test.image.gradle.internal.RequiredManifestText;
import org.framefork.database.test.image.manifest.DatabaseTestImageManifest;
import org.framefork.database.test.image.manifest.ManifestException;
import org.framefork.database.test.image.manifest.internal.JsonDocuments;
import org.gradle.api.Action;
import org.gradle.api.GradleException;
import org.gradle.api.Named;
import org.gradle.api.NamedDomainObjectContainer;
import org.gradle.api.file.ConfigurableFileCollection;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.file.RegularFile;
import org.gradle.api.logging.Logger;
import org.gradle.api.logging.Logging;
import org.gradle.api.provider.Property;
import org.gradle.api.provider.Provider;
import org.gradle.api.provider.ProviderFactory;
import org.gradle.api.tasks.Nested;

/**
 * One image, in {@code images { register("name") { } }}. The name matches {@code [a-z][A-Za-z0-9]*}, because the task names hold it:
 * {@code build<Name>TestImage}, {@code validate<Name>TestImage} and {@code archive<Name>Migrations}.
 */
public abstract class ImageSpec implements Named
{

    private static final Logger LOGGER = Logging.getLogger(ImageSpec.class);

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

    /**
     * The manifest {@value DatabaseTestImageManifest#FILE_NAME} in the working directory, as it is committed: what the last build of the image wrote, not
     * what the next one will write. Absent while the file does not exist; {@link #getRequiredManifest()} fails instead. The file is an input of the
     * configuration cache once the provider is read while the build is configured. Reading a file that is no manifest the plugin knows fails with the reader's
     * message.
     *
     * <pre>{@code
     * val image = databaseTestImages.images["shop"].manifest.map { it.image().reference() }
     * }</pre>
     */
    public Provider<DatabaseTestImageManifest> getManifest()
    {
        Provider<RegularFile> file = getWorkingDirectory().file(DatabaseTestImageManifest.FILE_NAME);
        String name = getName();
        return file.zip(getProviders().fileContents(file).getAsText(), (manifest, text) -> parse(name, manifest, text));
    }

    /**
     * {@link #getManifest()}, except that it is never absent: while the file does not exist, {@code get()}, {@code isPresent()} and {@code orNull} fail with
     * one message that names the image and its build task, for a build script that cannot go on without the manifest. Captured by a task action, the file is
     * read when the task runs, so the configuration cache entry stays valid when the first build of the image writes it.
     *
     * <pre>{@code
     * val image = databaseTestImages.images["shop"].requiredManifest.map { it.image().reference() }
     * }</pre>
     */
    public Provider<DatabaseTestImageManifest> getRequiredManifest()
    {
        Provider<RegularFile> file = getWorkingDirectory().file(DatabaseTestImageManifest.FILE_NAME);
        String name = getName();
        String buildCommand = "build" + DatabaseTestImagePlugin.capitalize(name) + "TestImage (or " + DatabaseTestImagePlugin.BUILD_ALL_TASK + ")";
        Provider<String> text = getProviders().of(RequiredManifestText.class, spec -> {
            spec.getParameters().getFile().set(file);
            spec.getParameters().getImageName().set(name);
            spec.getParameters().getBuildCommand().set(buildCommand);
        });
        return text.map(content -> parse(name, file.get(), content));
    }

    private static DatabaseTestImageManifest parse(String image, RegularFile manifest, String text)
    {
        try {
            DatabaseTestImageManifest parsed = DatabaseTestImageManifest.parse(text);
            LOGGER.info("Read the manifest {} with the JSON library {}", manifest.getAsFile(), JsonDocuments.libraryName().orElse("(none)"));
            return parsed;
        } catch (ManifestException e) {
            throw new GradleException("databaseTestImages { images { " + image + " } } cannot read " + manifest.getAsFile() + ": " + e.getMessage(), e);
        }
    }

    // Gradle injects services into abstract getters of its managed types.
    @Inject
    @SuppressWarnings("JavaxInjectOnAbstractMethod")
    protected abstract ProviderFactory getProviders();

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
