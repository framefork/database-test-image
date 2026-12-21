package org.framefork.database.test.image.gradle.internal;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.gradle.api.GradleException;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.provider.ValueSource;
import org.gradle.api.provider.ValueSourceParameters;

/**
 * The text of a manifest that must exist. A value source and not {@code orElse} on the manifest provider: the configuration cache evaluates the fallback of
 * {@code orElse} when it stores a task that holds the provider, even when the file exists, so the fallback must not be the failure. A value source is read
 * when the value is needed, and is an input of the configuration cache only when the build reads it while it is configured.
 */
public abstract class RequiredManifestText implements ValueSource<String, RequiredManifestText.Parameters>
{

    public interface Parameters extends ValueSourceParameters
    {

        RegularFileProperty getFile();

        Property<String> getImageName();

        Property<String> getBuildCommand();
    }

    @Override
    public String obtain()
    {
        Parameters parameters = getParameters();
        String image = parameters.getImageName().get();
        if (!parameters.getFile().isPresent()) {
            throw new GradleException("databaseTestImages { images { " + image + " { workingDirectory } } } is not set, so the image has no manifest.");
        }
        Path file = parameters.getFile().get().getAsFile().toPath();
        if (!Files.isRegularFile(file)) {
            throw new GradleException("The manifest of image " + image + " does not exist yet; run " + parameters.getBuildCommand().get()
                + " and commit the working directory. Expected: " + file);
        }
        try {
            return Files.readString(file, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot read the manifest " + file + " of image " + image, e);
        }
    }
}
