package org.framefork.database.test.image.internal.connection;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * Finds the account of a Google credentials file, as the Cloud SQL connector reads it: the connection's credentials file, else the application default
 * credentials, which are the file that {@code GOOGLE_APPLICATION_CREDENTIALS} names, else the file of {@code gcloud auth application-default login}.
 *
 * <ul>
 *   <li>A service account key holds its e-mail.</li>
 *   <li>Impersonated and external account credentials hold the e-mail of the service account they act as, in their impersonation URL.</li>
 *   <li>A person's credentials hold no e-mail. They are exchanged for an access token, and Google's OpenID Connect userinfo endpoint names the account:
 *       two calls to Google, through {@link UserAccounts}.</li>
 * </ul>
 *
 * <p>Other credentials name no account: {@code external_account_authorized_user}, and {@code external_account} without impersonation. The metadata server
 * of a Google Cloud machine is not asked, and on Windows the gcloud folder under {@code %APPDATA%} is not read. In each case, set the user name.
 */
public final class GoogleCredentialsIdentity implements IamIdentity
{

    private static final Pattern IMPERSONATED = Pattern.compile("/serviceAccounts/([^/:]+):generateAccessToken$");

    private static final Duration TIMEOUT = Duration.ofSeconds(30);

    /** The e-mail of a person's refresh token. */
    interface UserAccounts
    {

        String email(String clientId, String clientSecret, String refreshToken) throws IOException, InterruptedException;
    }

    private final Map<String, String> environment;

    private final Path home;

    private final UserAccounts userAccounts;

    GoogleCredentialsIdentity(Map<String, String> environment, Path home, UserAccounts userAccounts)
    {
        this.environment = Map.copyOf(environment);
        this.home = home;
        this.userAccounts = userAccounts;
    }

    /**
     * @param environment the environment of this process, which names the application default credentials, as the connector reads them; the gcloud
     *     configuration is in {@code user.home} unless {@code CLOUDSDK_CONFIG} names it
     */
    public static GoogleCredentialsIdentity of(Map<String, String> environment)
    {
        return new GoogleCredentialsIdentity(environment, Path.of(System.getProperty("user.home")), GoogleCredentialsIdentity::askGoogle);
    }

    @Override
    public Identity find(@Nullable Path credentialsFile)
    {
        Path file;
        String source;
        String variable = environment.get("GOOGLE_APPLICATION_CREDENTIALS");
        if (credentialsFile != null) {
            file = credentialsFile;
            source = "the credentials file " + file;
        } else if (variable != null && !variable.isBlank()) {
            file = Path.of(variable);
            source = "the file " + file + " that GOOGLE_APPLICATION_CREDENTIALS names";
        } else {
            file = gcloudConfig().resolve("application_default_credentials.json");
            source = "the application default credentials of gcloud, " + file;
        }
        if (!Files.isRegularFile(file)) {
            throw new ConnectionException(source + " does not exist");
        }
        JsonObject json;
        try {
            JsonElement element = JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8));
            if (!element.isJsonObject()) {
                throw new ConnectionException(source + " is no Google credentials file");
            }
            json = element.getAsJsonObject();
        } catch (IOException e) {
            throw new ConnectionException("cannot read " + source + ": " + e.getMessage(), e);
        } catch (JsonParseException e) {
            throw new ConnectionException(source + " is no Google credentials file");
        }
        String type = string(json, "type");
        String email = switch (type == null ? "" : type) {
            case "service_account" -> string(json, "client_email");
            case "impersonated_service_account", "external_account" -> impersonated(json);
            case "authorized_user" -> person(json, source);
            default -> null;
        };
        if (email == null || !email.contains("@")) {
            throw new ConnectionException(source + " names no account e-mail" + (type == null ? "" : " (credentials type '" + type + "')"));
        }
        return new Identity(email, source);
    }

    private @Nullable String person(JsonObject json, String source)
    {
        String clientId = string(json, "client_id");
        String clientSecret = string(json, "client_secret");
        String refreshToken = string(json, "refresh_token");
        if (clientId == null || clientSecret == null || refreshToken == null) {
            return null;
        }
        try {
            return userAccounts.email(clientId, clientSecret, refreshToken);
        } catch (IOException e) {
            throw new ConnectionException("cannot ask Google for the account of " + source + ": " + e.getMessage(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ConnectionException("cancelled while asking Google for the account of " + source, e);
        }
    }

    /** The account in the impersonation URL, {@code …/serviceAccounts/<e-mail>:generateAccessToken}, the one top-level value of that form. */
    private static @Nullable String impersonated(JsonObject json)
    {
        for (Map.Entry<String, JsonElement> entry : json.entrySet()) {
            JsonElement value = entry.getValue();
            if (value.isJsonPrimitive() && value.getAsJsonPrimitive().isString()) {
                Matcher matcher = IMPERSONATED.matcher(value.getAsString());
                if (matcher.find()) {
                    return URLDecoder.decode(matcher.group(1), StandardCharsets.UTF_8);
                }
            }
        }
        return null;
    }

    private Path gcloudConfig()
    {
        String config = environment.get("CLOUDSDK_CONFIG");
        return config != null && !config.isBlank() ? Path.of(config) : home.resolve(".config/gcloud");
    }

    private static @Nullable String string(JsonObject json, String name)
    {
        JsonElement value = json.get(name);
        return value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isString() ? value.getAsString() : null;
    }

    /**
     * Exchanges the refresh token for an access token, then asks the OpenID Connect userinfo endpoint for the account's e-mail, with the token as a Bearer
     * credential. Neither token appears in a message.
     */
    private static String askGoogle(String clientId, String clientSecret, String refreshToken) throws IOException, InterruptedException
    {
        try (HttpClient client = HttpClient.newBuilder().connectTimeout(TIMEOUT).build()) {
            String form = "grant_type=refresh_token&client_id=" + encode(clientId) + "&client_secret=" + encode(clientSecret) + "&refresh_token=" + encode(refreshToken);
            HttpResponse<String> token = client.send(HttpRequest.newBuilder(URI.create("https://oauth2.googleapis.com/token"))
                .timeout(TIMEOUT)
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(form))
                .build(), HttpResponse.BodyHandlers.ofString());
            String accessToken = token.statusCode() == 200 ? field(token.body(), "access_token") : null;
            if (accessToken == null) {
                throw new IOException("the token endpoint answered with the status " + token.statusCode());
            }
            HttpResponse<String> info = client.send(HttpRequest.newBuilder(URI.create("https://openidconnect.googleapis.com/v1/userinfo"))
                .timeout(TIMEOUT)
                .header("Authorization", "Bearer " + accessToken)
                .GET()
                .build(), HttpResponse.BodyHandlers.ofString());
            String email = info.statusCode() == 200 ? field(info.body(), "email") : null;
            if (email == null) {
                throw new IOException("the userinfo endpoint answered with the status " + info.statusCode() + (info.statusCode() == 200
                    ? " but named no e-mail; the credentials may lack the email scope" : ""));
            }
            return email;
        }
    }

    private static @Nullable String field(String body, String name)
    {
        try {
            JsonElement element = JsonParser.parseString(body);
            return element.isJsonObject() ? string(element.getAsJsonObject(), name) : null;
        } catch (JsonParseException e) {
            return null;
        }
    }

    private static String encode(String value)
    {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }
}
