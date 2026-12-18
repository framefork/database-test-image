package org.framefork.database.test.image.internal.registry;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.regex.Pattern;
import org.framefork.database.test.image.internal.connection.Secret;
import org.jspecify.annotations.Nullable;

/**
 * Finds the credential that Docker would use for a registry, without running {@code docker}.
 *
 * <p>The configurations, in their order: the JSON in {@code DOCKER_AUTH_CONFIG}, then {@code config.json} in {@code DOCKER_CONFIG}, or in {@code ~/.docker}
 * without it. The first configuration that has a credential for the registry gives it. Within one configuration:
 *
 * <ol>
 *   <li>a helper in {@code credHelpers} for the registry;</li>
 *   <li>otherwise the helper in {@code credsStore}, which keeps every registry's credential;</li>
 *   <li>otherwise the entry of the registry in {@code auths}: {@code auth} as base64 of {@code user:password}, or an {@code identitytoken}.</li>
 * </ol>
 *
 * <p>A helper is the program {@code docker-credential-<name>} on the {@code PATH}. It gets {@code get} as its argument and the registry on its standard input,
 * and prints {@code {"ServerURL", "Username", "Secret"}}.
 */
public final class DockerCredentials
{

    /** How long a credential helper may take, which may ask a keychain or a cloud login. */
    private static final long HELPER_TIMEOUT_SECONDS = 30;

    private static final Pattern HELPER_NAME = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]*");

    private DockerCredentials()
    {
    }

    /**
     * @param environment the environment that {@code docker} would see, which names the configuration and the {@code PATH} of the helpers
     * @return the credential, or empty when no configuration has one and the registry is read anonymously
     * @throws RegistryException when a configuration cannot be read or a helper fails
     */
    public static Optional<RegistryCredential> lookup(ImageRepository repository, Map<String, String> environment)
    {
        String inline = environment.get("DOCKER_AUTH_CONFIG");
        if (inline != null && !inline.isBlank()) {
            Optional<RegistryCredential> found = lookupIn(parse(inline, "DOCKER_AUTH_CONFIG"), repository, environment);
            if (found.isPresent()) {
                return found;
            }
        }
        Path file = configFile(environment);
        if (file == null || !Files.isRegularFile(file)) {
            return Optional.empty();
        }
        String text;
        try {
            text = Files.readString(file, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new RegistryException("Cannot read the Docker configuration " + file + ": " + e.getMessage(), e);
        }
        return lookupIn(parse(text, file.toString()), repository, environment);
    }

    private static @Nullable Path configFile(Map<String, String> environment)
    {
        String directory = environment.get("DOCKER_CONFIG");
        if (directory != null && !directory.isBlank()) {
            return Path.of(directory, "config.json");
        }
        String home = environment.get("HOME");
        return home == null || home.isBlank() ? null : Path.of(home, ".docker", "config.json");
    }

    private static JsonObject parse(String text, String source)
    {
        try {
            JsonElement element = JsonParser.parseString(text);
            if (!element.isJsonObject()) {
                throw new RegistryException("The Docker configuration in " + source + " is not a JSON object");
            }
            return element.getAsJsonObject();
        } catch (JsonParseException e) {
            throw new RegistryException("The Docker configuration in " + source + " is not valid JSON", e);
        }
    }

    private static Optional<RegistryCredential> lookupIn(JsonObject config, ImageRepository repository, Map<String, String> environment)
    {
        String helper = helperFor(config, repository);
        if (helper != null) {
            return fromHelper(helper, repository.credentialKey(), environment);
        }
        JsonObject auths = object(config, "auths");
        if (auths == null) {
            return Optional.empty();
        }
        String wanted = normalize(repository.credentialKey());
        for (Map.Entry<String, JsonElement> entry : auths.entrySet()) {
            if (normalize(entry.getKey()).equals(wanted) && entry.getValue().isJsonObject()) {
                Optional<RegistryCredential> credential = fromAuthEntry(entry.getValue().getAsJsonObject(), entry.getKey());
                if (credential.isPresent()) {
                    return credential;
                }
            }
        }
        return Optional.empty();
    }

    private static @Nullable String helperFor(JsonObject config, ImageRepository repository)
    {
        JsonObject helpers = object(config, "credHelpers");
        if (helpers != null) {
            String wanted = normalize(repository.credentialKey());
            for (Map.Entry<String, JsonElement> entry : helpers.entrySet()) {
                String name = string(entry.getValue());
                if (normalize(entry.getKey()).equals(wanted) && name != null && !name.isEmpty()) {
                    return name;
                }
            }
        }
        String store = string(config.get("credsStore"));
        return store == null || store.isEmpty() ? null : store;
    }

    private static Optional<RegistryCredential> fromAuthEntry(JsonObject entry, String key)
    {
        String identityToken = string(entry.get("identitytoken"));
        if (identityToken != null && !identityToken.isEmpty()) {
            return Optional.of(new RegistryCredential(RegistryCredential.IDENTITY_TOKEN_USER, new Secret(identityToken)));
        }
        String auth = string(entry.get("auth"));
        if (auth != null && !auth.isEmpty()) {
            String decoded;
            try {
                decoded = new String(Base64.getDecoder().decode(auth.trim()), StandardCharsets.UTF_8);
            } catch (IllegalArgumentException e) {
                throw new RegistryException("The auth of " + key + " in the Docker configuration is not base64");
            }
            int colon = decoded.indexOf(':');
            if (colon < 0) {
                throw new RegistryException("The auth of " + key + " in the Docker configuration is not user:password");
            }
            return Optional.of(new RegistryCredential(decoded.substring(0, colon), new Secret(decoded.substring(colon + 1))));
        }
        String username = string(entry.get("username"));
        String password = string(entry.get("password"));
        if (username != null && password != null) {
            return Optional.of(new RegistryCredential(username, new Secret(password)));
        }
        return Optional.empty();
    }

    /** Runs {@code docker-credential-<helper> get}; a helper that does not know the registry gives no credential, as with Docker. */
    private static Optional<RegistryCredential> fromHelper(String helper, String serverUrl, Map<String, String> environment)
    {
        if (!HELPER_NAME.matcher(helper).matches()) {
            throw new RegistryException("The Docker configuration names the credential helper '" + helper + "', which is not a program name");
        }
        String program = "docker-credential-" + helper;
        Path executable = findOnPath(program, environment.get("PATH"));
        if (executable == null) {
            throw new RegistryException("The Docker configuration names the credential helper " + helper + ", but " + program + " is not on the PATH");
        }
        ProcessBuilder builder = new ProcessBuilder(executable.toString(), "get");
        builder.environment().clear();
        builder.environment().putAll(environment);
        Process process;
        try {
            process = builder.start();
        } catch (IOException e) {
            throw new RegistryException("Cannot start the credential helper " + executable + ": " + e.getMessage(), e);
        }
        byte[] output;
        byte[] errors;
        try {
            // Standard output holds the secret and is only parsed; standard error holds the helper's messages and is the only stream ever shown.
            CompletableFuture<byte[]> read = CompletableFuture.supplyAsync(() -> readAll(process.getInputStream()), runnable -> Thread.ofVirtual().start(runnable));
            CompletableFuture<byte[]> readErrors = CompletableFuture.supplyAsync(() -> readAll(process.getErrorStream()), runnable -> Thread.ofVirtual().start(runnable));
            try (OutputStream input = process.getOutputStream()) {
                input.write(serverUrl.getBytes(StandardCharsets.UTF_8));
            } catch (IOException e) {
                // A helper that answers without reading its input closes the pipe; its answer still counts.
            }
            if (!process.waitFor(HELPER_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                throw new RegistryException("The credential helper " + program + " did not answer within " + HELPER_TIMEOUT_SECONDS + " s");
            }
            output = read.get(HELPER_TIMEOUT_SECONDS, TimeUnit.SECONDS);
            errors = readErrors.get(HELPER_TIMEOUT_SECONDS, TimeUnit.SECONDS);
        } catch (ExecutionException | TimeoutException e) {
            process.destroyForcibly();
            throw new RegistryException("Cannot read the answer of the credential helper " + program, e);
        } catch (InterruptedException e) {
            process.destroyForcibly();
            Thread.currentThread().interrupt();
            throw new RegistryException("Interrupted while asking the credential helper " + program, e);
        }
        String text = new String(output, StandardCharsets.UTF_8).trim();
        if (process.exitValue() != 0) {
            // Helpers print "credentials not found" on standard output; the check reads it and never shows it.
            String message = new String(errors, StandardCharsets.UTF_8).trim();
            if (text.toLowerCase(Locale.ROOT).contains("credentials not found") || message.toLowerCase(Locale.ROOT).contains("credentials not found")) {
                return Optional.empty();
            }
            String firstLine = message.lines().findFirst().orElse("");
            throw new RegistryException("The credential helper " + program + " failed with exit code " + process.exitValue()
                + (firstLine.isEmpty() ? "" : ": " + (firstLine.length() > 200 ? firstLine.substring(0, 200) : firstLine)));
        }
        JsonObject answer;
        try {
            JsonElement element = JsonParser.parseString(text);
            if (!element.isJsonObject()) {
                throw new RegistryException("The credential helper " + program + " did not print a JSON object");
            }
            answer = element.getAsJsonObject();
        } catch (JsonParseException e) {
            // The message of the parser could quote the secret.
            throw new RegistryException("The credential helper " + program + " did not print valid JSON");
        }
        String username = string(answer.get("Username"));
        String secret = string(answer.get("Secret"));
        if (username == null || secret == null || secret.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(new RegistryCredential(username, new Secret(secret)));
    }

    private static byte[] readAll(InputStream input)
    {
        try (input) {
            return input.readAllBytes();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static @Nullable Path findOnPath(String program, @Nullable String path)
    {
        if (path == null) {
            return null;
        }
        for (String directory : path.split(File.pathSeparator)) {
            if (directory.isEmpty()) {
                continue;
            }
            Path candidate = Path.of(directory, program);
            if (Files.isRegularFile(candidate) && Files.isExecutable(candidate)) {
                return candidate;
            }
        }
        return null;
    }

    /**
     * The host of a key of Docker's configuration: without the scheme, the path and the case, and with Docker Hub's names as one. Docker writes keys as
     * {@code registry.example.com} or {@code https://registry.example.com/v1/}.
     */
    static String normalize(String key)
    {
        String host = key.toLowerCase(Locale.ROOT);
        if (host.startsWith("https://")) {
            host = host.substring("https://".length());
        } else if (host.startsWith("http://")) {
            host = host.substring("http://".length());
        }
        int slash = host.indexOf('/');
        if (slash >= 0) {
            host = host.substring(0, slash);
        }
        return switch (host) {
            case "docker.io", "index.docker.io", "registry-1.docker.io", "registry.hub.docker.com" -> "index.docker.io";
            default -> host;
        };
    }

    private static @Nullable JsonObject object(JsonObject parent, String name)
    {
        JsonElement element = parent.get(name);
        return element != null && element.isJsonObject() ? element.getAsJsonObject() : null;
    }

    private static @Nullable String string(@Nullable JsonElement element)
    {
        return element != null && element.isJsonPrimitive() && element.getAsJsonPrimitive().isString() ? element.getAsString() : null;
    }
}
