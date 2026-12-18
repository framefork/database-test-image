package org.framefork.database.test.image.internal.registry;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;

/**
 * Lists the tags of a repository with the registry API, {@code GET /v2/<name>/tags/list}.
 *
 * <ul>
 *   <li>Pages follow the {@code Link} header with {@code rel="next"} until it is gone, as some registries return only 100 tags without it. A next page must
 *     be on the same scheme, host and port, so the authorization never goes to another server.</li>
 *   <li>A {@code 401} with a {@code Bearer} challenge asks the challenge's realm for a token, with the credential when there is one: Basic for a password,
 *     a {@code refresh_token} grant for an identity token. A {@code Basic} challenge gets the credential directly.</li>
 *   <li>A {@code 404} with {@code NAME_UNKNOWN} is a repository without tags, as a registry answers for a repository nobody pushed to.</li>
 * </ul>
 *
 * <p>Every other answer fails with a message that holds no credential and no token.
 */
public final class RegistryTags
{

    /** A registry that pages one tag at a time would otherwise keep the build waiting for long. */
    private static final int MAX_PAGES = 1000;

    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(10);

    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(30);

    private static final Pattern NEXT_LINK = Pattern.compile("<([^>]*)>\\s*;[^,]*?\\brel=\"?next\"?", Pattern.CASE_INSENSITIVE);

    /** An OCI error code is upper-case letters and underscores; anything else is not shown. */
    private static final Pattern ERROR_CODE = Pattern.compile("[A-Z_]{1,64}");

    private static final Pattern CHALLENGE_PARAMETER = Pattern.compile("([A-Za-z_]+)=(?:\"([^\"]*)\"|([^,\\s]*))");

    private final HttpClient client;

    public RegistryTags()
    {
        this(HttpClient.newBuilder().connectTimeout(CONNECT_TIMEOUT).followRedirects(HttpClient.Redirect.NEVER).build());
    }

    RegistryTags(HttpClient client)
    {
        this.client = client;
    }

    /**
     * @return every tag of the repository, in the registry's order; empty for a repository that does not exist
     * @throws RegistryException when the registry cannot be reached, refuses the credential, or answers something else than a tag list
     */
    public List<String> list(ImageRepository repository, Optional<RegistryCredential> credential)
    {
        List<String> tags = new ArrayList<>();
        Set<URI> visited = new HashSet<>();
        URI page = repository.tagsUri();
        String authorization = null;
        for (int pages = 0; pages < MAX_PAGES; pages++) {
            if (!visited.add(page)) {
                throw new RegistryException(repository.host() + " links the tags of " + repository.path() + " back to a page it already gave");
            }
            HttpResponse<String> response = get(page, authorization);
            if (response.statusCode() == 401) {
                authorization = authorize(repository, response, credential);
                response = get(page, authorization);
                if (response.statusCode() == 401) {
                    throw new RegistryException(repository.host() + " refuses " + (credential.isPresent() ? "the credential" : "an anonymous read")
                        + " for the tags of " + repository.path() + " (HTTP 401)");
                }
            }
            int status = response.statusCode();
            if (status == 404 && errorCodes(response).contains("NAME_UNKNOWN")) {
                return List.of();
            }
            if (status != 200) {
                throw new RegistryException(repository.host() + " answers the tags of " + repository.path() + " with HTTP " + status + errorCodes(response));
            }
            tags.addAll(tagsOf(response, repository));
            URI next = nextPage(response, page);
            if (next == null) {
                return tags;
            }
            if (!sameOrigin(page, next)) {
                throw new RegistryException(repository.host() + " links the next page of tags to another server, " + next.getHost() + ", which gets no credential");
            }
            page = next;
        }
        throw new RegistryException(repository.host() + " gives more than " + MAX_PAGES + " pages of tags for " + repository.path());
    }

    private HttpResponse<String> get(URI uri, @Nullable String authorization)
    {
        HttpRequest.Builder request = HttpRequest.newBuilder(uri).timeout(REQUEST_TIMEOUT).header("Accept", "application/json").GET();
        if (authorization != null) {
            request.header("Authorization", authorization);
        }
        return send(request.build(), uri);
    }

    private HttpResponse<String> send(HttpRequest request, URI uri)
    {
        try {
            return client.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new RegistryException("Cannot reach " + uri.getScheme() + "://" + uri.getAuthority() + ": " + e, e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new RegistryException("Interrupted while listing the tags at " + uri.getAuthority(), e);
        }
    }

    /** The {@code Authorization} header that the challenge of a {@code 401} asks for. */
    private String authorize(ImageRepository repository, HttpResponse<String> response, Optional<RegistryCredential> credential)
    {
        List<String> challenges = response.headers().allValues("WWW-Authenticate");
        for (String challenge : challenges) {
            String scheme = challenge.trim().split("\\s+", 2)[0].toLowerCase(Locale.ROOT);
            if (scheme.equals("bearer")) {
                return "Bearer " + token(repository, parameters(challenge), credential);
            }
        }
        for (String challenge : challenges) {
            if (challenge.trim().toLowerCase(Locale.ROOT).startsWith("basic")) {
                RegistryCredential basic = credential.orElseThrow(() -> new RegistryException(
                    repository.host() + " needs a credential to list the tags of " + repository.path() + "; log in with docker login " + repository.host()));
                if (basic.identityToken()) {
                    throw new RegistryException(repository.host() + " asks for Basic authentication, but Docker keeps an identity token for it");
                }
                return basicHeader(basic);
            }
        }
        throw new RegistryException(repository.host() + " answers the tags of " + repository.path() + " with HTTP 401 and no Bearer or Basic challenge");
    }

    /** A token from the realm of a Bearer challenge. */
    private String token(ImageRepository repository, Map<String, String> challenge, Optional<RegistryCredential> credential)
    {
        String realm = challenge.get("realm");
        if (realm == null || realm.isBlank()) {
            throw new RegistryException(repository.host() + " asks for a Bearer token without naming its realm");
        }
        URI realmUri;
        try {
            realmUri = URI.create(realm);
        } catch (IllegalArgumentException e) {
            throw new RegistryException(repository.host() + " names the token realm " + realm + ", which is not a URL", e);
        }
        String scheme = realmUri.getScheme() == null ? "" : realmUri.getScheme().toLowerCase(Locale.ROOT);
        boolean loopback = realmUri.getHost() != null && ImageRepository.loopbackHost(realmUri.getHost());
        if (!scheme.equals("https") && !(scheme.equals("http") && loopback)) {
            throw new RegistryException(repository.host() + " names the token realm " + realmUri.getScheme() + "://" + realmUri.getAuthority()
                + ", which is not HTTPS; the credential is sent only over HTTPS");
        }
        Map<String, String> query = new LinkedHashMap<>();
        String service = challenge.get("service");
        if (service != null) {
            query.put("service", service);
        }
        String scope = challenge.get("scope");
        query.put("scope", scope != null ? scope : "repository:" + repository.path() + ":pull");

        HttpResponse<String> response;
        RegistryCredential secret = credential.orElse(null);
        if (secret != null && secret.identityToken()) {
            Map<String, String> form = new LinkedHashMap<>(query);
            form.put("grant_type", "refresh_token");
            form.put("refresh_token", secret.secret().reveal());
            form.put("client_id", "database-test-image");
            HttpRequest request = HttpRequest.newBuilder(realmUri).timeout(REQUEST_TIMEOUT)
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(encode(form)))
                .build();
            response = send(request, realmUri);
        } else {
            URI uri = URI.create(realm + (realm.contains("?") ? "&" : "?") + encode(query));
            HttpRequest.Builder request = HttpRequest.newBuilder(uri).timeout(REQUEST_TIMEOUT).GET();
            if (secret != null) {
                request.header("Authorization", basicHeader(secret));
            }
            response = send(request.build(), realmUri);
        }
        if (response.statusCode() != 200) {
            throw new RegistryException("The token server " + realmUri.getAuthority() + " of " + repository.host() + " refuses "
                + (secret != null ? "the credential" : "an anonymous read") + " with HTTP " + response.statusCode());
        }
        JsonObject answer = json(response, "The token server " + realmUri.getAuthority());
        for (String field : List.of("token", "access_token")) {
            JsonElement value = answer.get(field);
            if (value != null && value.isJsonPrimitive() && !value.getAsString().isEmpty()) {
                return value.getAsString();
            }
        }
        throw new RegistryException("The token server " + realmUri.getAuthority() + " of " + repository.host() + " answers without a token");
    }

    private static List<String> tagsOf(HttpResponse<String> response, ImageRepository repository)
    {
        JsonObject answer = json(response, repository.host());
        JsonElement tags = answer.get("tags");
        if (tags == null || tags.isJsonNull()) {
            return List.of();
        }
        if (!tags.isJsonArray()) {
            throw new RegistryException(repository.host() + " answers the tags of " + repository.path() + " without a list of tags");
        }
        List<String> names = new ArrayList<>();
        for (JsonElement tag : tags.getAsJsonArray()) {
            if (tag.isJsonPrimitive()) {
                names.add(tag.getAsString());
            }
        }
        return names;
    }

    private static JsonObject json(HttpResponse<String> response, String who)
    {
        try {
            JsonElement element = JsonParser.parseString(response.body());
            if (element.isJsonObject()) {
                return element.getAsJsonObject();
            }
        } catch (JsonParseException e) {
            // The parser's message could quote a token, so it is not repeated.
        }
        throw new RegistryException(who + " answers with something else than a JSON object");
    }

    /** The {@code rel="next"} link, resolved against the page it came with, or null on the last page. */
    static @Nullable URI nextPage(HttpResponse<String> response, URI page)
    {
        for (String link : response.headers().allValues("Link")) {
            Matcher matcher = NEXT_LINK.matcher(link);
            if (matcher.find()) {
                try {
                    return page.resolve(matcher.group(1));
                } catch (IllegalArgumentException e) {
                    throw new RegistryException(page.getAuthority() + " links the next page of tags to " + matcher.group(1) + ", which is not a URL", e);
                }
            }
        }
        return null;
    }

    private static boolean sameOrigin(URI a, URI b)
    {
        return a.getScheme().equalsIgnoreCase(String.valueOf(b.getScheme())) && a.getAuthority().equalsIgnoreCase(String.valueOf(b.getAuthority()));
    }

    /** The parameters of a challenge such as {@code Bearer realm="https://auth.example.com/token",service="registry.example.com",scope="..."}. */
    static Map<String, String> parameters(String challenge)
    {
        Map<String, String> parameters = new LinkedHashMap<>();
        String trimmed = challenge.trim();
        int space = trimmed.indexOf(' ');
        Matcher matcher = CHALLENGE_PARAMETER.matcher(space < 0 ? "" : trimmed.substring(space + 1));
        while (matcher.find()) {
            parameters.put(matcher.group(1).toLowerCase(Locale.ROOT), matcher.group(2) != null ? matcher.group(2) : matcher.group(3));
        }
        return parameters;
    }

    private static String basicHeader(RegistryCredential credential)
    {
        return "Basic " + Base64.getEncoder().encodeToString((credential.username() + ":" + credential.secret().reveal()).getBytes(StandardCharsets.UTF_8));
    }

    private static String encode(Map<String, String> parameters)
    {
        return parameters.entrySet().stream()
            .map(entry -> URLEncoder.encode(entry.getKey(), StandardCharsets.UTF_8) + "=" + URLEncoder.encode(entry.getValue(), StandardCharsets.UTF_8))
            .collect(Collectors.joining("&"));
    }

    /**
     * The OCI error codes of an answer, such as {@code : DENIED, NAME_INVALID}. The body itself is never shown, because a registry or a proxy in front of it
     * can echo the request, its headers included.
     */
    static String errorCodes(HttpResponse<String> response)
    {
        Set<String> codes = new LinkedHashSet<>();
        try {
            JsonElement element = JsonParser.parseString(response.body());
            if (element.isJsonObject() && element.getAsJsonObject().get("errors") instanceof JsonArray errors) {
                for (JsonElement error : errors) {
                    if (error.isJsonObject() && error.getAsJsonObject().get("code") instanceof JsonPrimitive code && code.isString()
                        && ERROR_CODE.matcher(code.getAsString()).matches()) {
                        codes.add(code.getAsString());
                    }
                }
            }
        } catch (JsonParseException e) {
            // No OCI error document.
        }
        return codes.isEmpty() ? "" : ": " + String.join(", ", codes);
    }
}
