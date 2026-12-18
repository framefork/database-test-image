package org.framefork.database.test.image.internal.registry;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import org.framefork.database.test.image.internal.connection.Secret;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * The registry API against a fake registry on the loopback address: the Bearer flow with its token server, Basic authentication, {@code Link} pages and the
 * answers that make the build build.
 */
class RegistryTagsTest
{

    private static final RegistryCredential PASSWORD = new RegistryCredential("reader", new Secret("reader-password"));

    private HttpServer server;

    private String origin;

    /** Every request as {@code METHOD path?query [Authorization]}, and the bodies of the token server's POSTs. */
    private final List<String> requests = Collections.synchronizedList(new ArrayList<>());

    private final List<String> forms = Collections.synchronizedList(new ArrayList<>());

    @BeforeEach
    void start() throws IOException
    {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.start();
        origin = "127.0.0.1:" + server.getAddress().getPort();
    }

    @AfterEach
    void stop()
    {
        server.stop(0);
    }

    @Test
    void theBearerFlowGetsATokenWithTheCredentialAndFollowsEveryLinkPage()
    {
        String challenge = "Bearer realm=\"http://" + origin + "/token\",service=\"fake-registry\",scope=\"repository:team/shop:pull\"";
        route("/token", exchange -> {
            String query = String.valueOf(exchange.getRequestURI().getRawQuery());
            boolean valid = basic("reader", "reader-password").equals(exchange.getRequestHeaders().getFirst("Authorization"))
                && query.equals("service=fake-registry&scope=repository%3Ateam%2Fshop%3Apull");
            respond(exchange, valid ? 200 : 401, valid ? "{\"access_token\": \"page-token\"}" : "{}", null);
        });
        route("/v2/team/shop/tags/list", exchange -> {
            if (!"Bearer page-token".equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
                respond(exchange, 401, "{\"errors\": [{\"code\": \"UNAUTHORIZED\"}]}", challenge);
                return;
            }
            String last = exchange.getRequestURI().getQuery();
            if ("n=1000".equals(last)) {
                exchange.getResponseHeaders().add("Link", "</v2/team/shop/tags/list?last=b&n=2>; rel=\"next\"");
                respond(exchange, 200, "{\"name\": \"team/shop\", \"tags\": [\"a\", \"b\"]}", null);
            } else if (last.equals("last=b&n=2")) {
                exchange.getResponseHeaders().add("Link", "<http://" + origin + "/v2/team/shop/tags/list?last=d&n=2>; rel=\"next\"");
                respond(exchange, 200, "{\"name\": \"team/shop\", \"tags\": [\"c\", \"d\"]}", null);
            } else {
                respond(exchange, 200, "{\"name\": \"team/shop\", \"tags\": [\"e\"]}", null);
            }
        });

        assertThat(new RegistryTags().list(repository(), Optional.of(PASSWORD))).containsExactly("a", "b", "c", "d", "e");
        assertThat(requests).containsExactly(
            "GET /v2/team/shop/tags/list?n=1000",
            "GET /token?service=fake-registry&scope=repository%3Ateam%2Fshop%3Apull [Basic]",
            "GET /v2/team/shop/tags/list?n=1000 [Bearer]",
            "GET /v2/team/shop/tags/list?last=b&n=2 [Bearer]",
            "GET /v2/team/shop/tags/list?last=d&n=2 [Bearer]");
    }

    @Test
    void anAnonymousBearerFlowAsksForThePullScopeWhenTheChallengeNamesNone()
    {
        route("/token", exchange -> respond(exchange, 200, "{\"token\": \"anonymous-token\"}", null));
        route("/v2/team/shop/tags/list", exchange -> {
            if (exchange.getRequestHeaders().getFirst("Authorization") == null) {
                respond(exchange, 401, "", "Bearer realm=\"http://" + origin + "/token\"");
            } else {
                respond(exchange, 200, "{\"name\": \"team/shop\", \"tags\": null}", null);
            }
        });

        assertThat(new RegistryTags().list(repository(), Optional.empty())).isEmpty();
        assertThat(requests).contains("GET /token?scope=repository%3Ateam%2Fshop%3Apull");
    }

    @Test
    void anIdentityTokenIsExchangedWithARefreshTokenGrant()
    {
        route("/token", exchange -> {
            forms.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            respond(exchange, 200, "{\"access_token\": \"refreshed\"}", null);
        });
        route("/v2/team/shop/tags/list", exchange -> {
            if ("Bearer refreshed".equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
                respond(exchange, 200, "{\"tags\": [\"x\"]}", null);
            } else {
                respond(exchange, 401, "", "Bearer realm=\"http://" + origin + "/token\",service=\"fake-registry\"");
            }
        });

        RegistryCredential identity = new RegistryCredential("<token>", new Secret("refresh-me"));
        assertThat(new RegistryTags().list(repository(), Optional.of(identity))).containsExactly("x");
        assertThat(forms).singleElement().asString().contains("grant_type=refresh_token", "refresh_token=refresh-me", "service=fake-registry",
            "scope=repository%3Ateam%2Fshop%3Apull");
    }

    @Test
    void aBasicChallengeGetsTheCredentialDirectly()
    {
        route("/v2/team/shop/tags/list", exchange -> {
            if (basic("reader", "reader-password").equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
                respond(exchange, 200, "{\"tags\": [\"x\", \"y\"]}", null);
            } else {
                respond(exchange, 401, "", "Basic realm=\"fake\"");
            }
        });

        assertThat(new RegistryTags().list(repository(), Optional.of(PASSWORD))).containsExactly("x", "y");
        assertThatThrownBy(() -> new RegistryTags().list(repository(), Optional.empty()))
            .isInstanceOf(RegistryException.class)
            .hasMessage(origin + " needs a credential to list the tags of team/shop; log in with docker login " + origin);
        RegistryCredential wrong = new RegistryCredential("reader", new Secret("wrong-password"));
        assertThatThrownBy(() -> new RegistryTags().list(repository(), Optional.of(wrong)))
            .hasMessage(origin + " refuses the credential for the tags of team/shop (HTTP 401)");
    }

    @Test
    void anUnknownRepositoryHasNoTags()
    {
        route("/v2/team/shop/tags/list", exchange -> respond(exchange, 404, "{\"errors\": [{\"code\": \"NAME_UNKNOWN\", \"message\": \"repository name not known\"}]}", null));

        assertThat(new RegistryTags().list(repository(), Optional.of(PASSWORD))).isEmpty();
    }

    @Test
    void otherAnswersFailWithoutTheCredentialOrTheToken()
    {
        route("/token", exchange -> respond(exchange, 403, "{\"details\": \"no\"}", null));
        route("/v2/team/shop/tags/list", exchange -> respond(exchange, 401, "", "Bearer realm=\"http://" + origin + "/token\""));
        assertThatThrownBy(() -> new RegistryTags().list(repository(), Optional.of(PASSWORD)))
            .hasMessage("The token server " + origin + " of " + origin + " refuses the credential with HTTP 403")
            .hasMessageNotContaining("reader-password");

        route("/v2/team/denied/tags/list", exchange -> respond(exchange, 403,
            "{\"errors\": [{\"code\": \"DENIED\", \"message\": \"echoed Authorization: Basic c2VjcmV0\"}, {\"code\": \"<script>\"}]}", null));
        assertThatThrownBy(() -> new RegistryTags().list(ImageRepository.parse(origin + "/team/denied"), Optional.empty()))
            .hasMessage(origin + " answers the tags of team/denied with HTTP 403: DENIED");

        route("/v2/team/other/tags/list", exchange -> respond(exchange, 500, "upstream down", null));
        assertThatThrownBy(() -> new RegistryTags().list(ImageRepository.parse(origin + "/team/other"), Optional.empty()))
            .hasMessage(origin + " answers the tags of team/other with HTTP 500");

        route("/v2/team/away/tags/list", exchange -> {
            exchange.getResponseHeaders().add("Link", "<http://localhost:1/v2/team/away/tags/list?last=a>; rel=\"next\"");
            respond(exchange, 200, "{\"tags\": [\"a\"]}", null);
        });
        assertThatThrownBy(() -> new RegistryTags().list(ImageRepository.parse(origin + "/team/away"), Optional.of(PASSWORD)))
            .hasMessage(origin + " links the next page of tags to another server, localhost, which gets no credential");

        route("/v2/team/loop/tags/list", exchange -> {
            exchange.getResponseHeaders().add("Link", "</v2/team/loop/tags/list>; rel=\"next\"");
            respond(exchange, 200, "{\"tags\": [\"a\"]}", null);
        });
        assertThatThrownBy(() -> new RegistryTags().list(ImageRepository.parse(origin + "/team/loop"), Optional.empty()))
            .hasMessage(origin + " links the tags of team/loop back to a page it already gave");

        route("/v2/team/plain/tags/list", exchange -> respond(exchange, 401, "", "Bearer realm=\"http://auth.example.com/token\""));
        assertThatThrownBy(() -> new RegistryTags().list(ImageRepository.parse(origin + "/team/plain"), Optional.of(PASSWORD)))
            .hasMessage(origin + " names the token realm http://auth.example.com, which is not HTTPS; the credential is sent only over HTTPS");
    }

    @Test
    void anUnreachableRegistryFails()
    {
        assertThatThrownBy(() -> new RegistryTags().list(ImageRepository.parse("127.0.0.1:1/team/shop"), Optional.of(PASSWORD)))
            .isInstanceOf(RegistryException.class)
            .hasMessageStartingWith("Cannot reach http://127.0.0.1:1: ")
            .hasMessageNotContaining("reader-password");
    }

    @Test
    void challengeParametersAreReadQuotedOrBare()
    {
        assertThat(RegistryTags.parameters("Bearer realm=\"https://auth.example.com/token\",service=registry.example.com, scope=\"repository:a/b:pull,push\""))
            .containsEntry("realm", "https://auth.example.com/token")
            .containsEntry("service", "registry.example.com")
            .containsEntry("scope", "repository:a/b:pull,push");
    }

    private ImageRepository repository()
    {
        return ImageRepository.parse(origin + "/team/shop");
    }

    private interface Handler
    {

        void handle(HttpExchange exchange) throws IOException;
    }

    private void route(String path, Handler handler)
    {
        server.createContext(path, exchange -> {
            String authorization = exchange.getRequestHeaders().getFirst("Authorization");
            String query = exchange.getRequestURI().getRawQuery();
            requests.add(exchange.getRequestMethod() + " " + exchange.getRequestURI().getPath() + (query == null ? "" : "?" + query)
                + (authorization == null ? "" : " [" + authorization.split(" ")[0] + "]"));
            try (exchange) {
                handler.handle(exchange);
            }
        });
    }

    private static void respond(HttpExchange exchange, int status, String body, @Nullable String challenge) throws IOException
    {
        if (challenge != null) {
            exchange.getResponseHeaders().add("WWW-Authenticate", challenge);
        }
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
        if (bytes.length > 0) {
            exchange.getResponseBody().write(bytes);
        }
    }

    private static String basic(String user, String password)
    {
        return "Basic " + Base64.getEncoder().encodeToString((user + ":" + password).getBytes(StandardCharsets.UTF_8));
    }
}
