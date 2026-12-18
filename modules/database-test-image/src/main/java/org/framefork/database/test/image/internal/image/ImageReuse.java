package org.framefork.database.test.image.internal.image;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;
import org.framefork.database.test.image.internal.registry.DockerCredentials;
import org.framefork.database.test.image.internal.registry.ImageRepository;
import org.framefork.database.test.image.internal.registry.RegistryCredential;
import org.framefork.database.test.image.internal.registry.RegistryException;
import org.framefork.database.test.image.internal.registry.RegistryTags;
import org.framefork.database.test.image.internal.schema.BuildLog;

/**
 * Finds an image that already holds the same content, so the build can reuse its tag instead of building.
 *
 * <p>A pushed build looks in the registry, with the credential that Docker would use; a local build looks in the local image store. A tag holds the
 * content when it is {@code <yyyyMMddHHmm>-<hash>} with the same hash, and of several such tags the earliest one wins, so the same content keeps its tag.
 * When the tags cannot be listed, the build logs why and builds.
 */
public final class ImageReuse
{

    private ImageReuse()
    {
    }

    /**
     * @param push whether the build pushes, which decides between the registry and the local image store
     * @param docker the program and the environment whose Docker configuration holds the registry's credential
     * @return the tag of an image with the same content, or empty when the build has to build
     */
    public static Optional<String> existingTag(boolean push, ImageRepository repository, String hash, DockerCli docker, BuildLog log)
    {
        return existingTag(push, repository, hash, docker, new RegistryTags(), log);
    }

    static Optional<String> existingTag(boolean push, ImageRepository repository, String hash, DockerCli docker, RegistryTags registry, BuildLog log)
    {
        List<String> tags;
        try {
            tags = push ? registryTags(repository, docker, registry) : localTags(repository, docker);
        } catch (RegistryException | ImageException e) {
            log.warn("Cannot list the tags of " + repository.name() + ", so the image is built: " + e.getMessage());
            return Optional.empty();
        }
        Optional<String> earliest = earliestTag(tags, hash);
        earliest.ifPresent(tag -> log.info("The content " + hash + " already exists as " + repository.name() + ":" + tag + "; nothing is built"));
        return earliest;
    }

    /** The lexicographically smallest, so earliest, tag {@code <12 digits>-<hash>}. A tag that is the hash alone does not count. */
    static Optional<String> earliestTag(Collection<String> tags, String hash)
    {
        Pattern pattern = Pattern.compile("\\d{12}-" + Pattern.quote(hash));
        return tags.stream().filter(tag -> pattern.matcher(tag).matches()).sorted().findFirst();
    }

    private static List<String> registryTags(ImageRepository repository, DockerCli docker, RegistryTags registry)
    {
        Map<String, String> own = docker.environment();
        Map<String, String> environment = own != null ? own : System.getenv();
        Optional<RegistryCredential> credential = DockerCredentials.lookup(repository, environment);
        return registry.list(repository, credential);
    }

    private static List<String> localTags(ImageRepository repository, DockerCli docker)
    {
        List<String> arguments = List.of("image", "ls", "--format", "{{.Tag}}", repository.name());
        DockerCli.Result result = docker.query(arguments);
        if (result.exitCode() != 0) {
            throw new ImageException(docker.describe(arguments) + " failed with exit code " + result.exitCode() + ": " + String.join("\n", result.lines()));
        }
        return result.lines().stream().map(String::strip).filter(tag -> !tag.isEmpty() && !tag.equals("<none>")).toList();
    }
}
