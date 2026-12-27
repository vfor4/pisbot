package com.pisbot.oauth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.util.UriComponentsBuilder;

@Timeout(30)
class OAuthTest {

    @TempDir
    Path dir;

    private final ObjectMapper json = new ObjectMapper().findAndRegisterModules();
    private final List<String> tokenRequests = new CopyOnWriteArrayList<>();
    private final List<String> apiCalls = new CopyOnWriteArrayList<>();
    private volatile int tokenStatus = 200;
    private volatile String tokenResponse =
            "{\"access_token\":\"access-2\",\"refresh_token\":\"refresh-2\",\"expires_in\":3600}";
    private HttpServer server;
    private String baseUrl;

    @BeforeEach
    void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/token", exchange -> {
            String form = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            tokenRequests.add(form + " " + exchange.getRequestHeaders().getFirst("Authorization"));
            byte[] body = tokenResponse.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(tokenStatus, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.createContext("/api", exchange -> {
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            String authorization = exchange.getRequestHeaders().getFirst("Authorization");
            apiCalls.add(authorization + " " + body);
            exchange.sendResponseHeaders("Bearer access-2".equals(authorization) ? 200 : 401, -1);
            exchange.close();
        });
        server.start();
        baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    @Test
    void usesSavedTokenWhileItIsValid() throws Exception {
        save(Instant.now().plusSeconds(3600));

        assertThat(service("").accessToken()).isEqualTo("access-1");
        assertThat(tokenRequests).isEmpty();
    }

    @Test
    void refreshesExpiringTokenAndSavesTheNewOne() throws Exception {
        save(Instant.now().plusSeconds(30));

        assertThat(service("").accessToken()).isEqualTo("access-2");
        assertThat(tokenRequests).containsExactly(
                "grant_type=refresh_token&refresh_token=refresh-1&client_id=my-app null");
        OAuthToken saved = store().load().orElseThrow();
        assertThat(saved.refreshToken()).isEqualTo("refresh-2");
        assertThat(saved.expiresAt()).isAfter(Instant.now().plusSeconds(3000));
        assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(tokenFile())))
                .isEqualTo("rw-------");
    }

    @Test
    void keepsRefreshTokenWhenProviderSendsNoNewOne() throws Exception {
        save(Instant.now());
        tokenResponse = "{\"access_token\":\"access-2\",\"expires_in\":3600}";

        service("").accessToken();

        assertThat(store().load().orElseThrow().refreshToken()).isEqualTo("refresh-1");
    }

    @Test
    void sendsClientSecretAsBasicAuth() throws Exception {
        save(Instant.now());

        service("s3cret").accessToken();

        assertThat(tokenRequests).containsExactly(
                "grant_type=refresh_token&refresh_token=refresh-1 Basic bXktYXBwOnMzY3JldA==");
    }

    @Test
    void refreshesOnceForManyThreads() throws Exception {
        save(Instant.now());
        OAuthTokenService service = service("");

        try (var threads = Executors.newFixedThreadPool(16)) {
            List<Future<String>> results = new ArrayList<>();
            for (int i = 0; i < 16; i++) {
                results.add(threads.submit(service::accessToken));
            }
            for (Future<String> result : results) {
                assertThat(result.get()).isEqualTo("access-2");
            }
        }
        assertThat(tokenRequests).hasSize(1);
    }

    @Test
    void asksForLoginWhenRefreshTokenIsRejectedOrMissing() throws Exception {
        assertThatThrownBy(() -> service("").accessToken()).isInstanceOf(LoginRequiredException.class);

        save(Instant.now());
        tokenStatus = 400;
        tokenResponse = "{\"error\":\"invalid_grant\"}";
        assertThatThrownBy(() -> service("").accessToken()).isInstanceOf(LoginRequiredException.class);

        tokenStatus = 503;
        tokenResponse = "down";
        assertThatThrownBy(() -> service("").accessToken())
                .isExactlyInstanceOf(OAuthException.class)
                .hasMessageContaining("503");
    }

    @Test
    void webClientRetriesOnceWithNewTokenAfter401() throws Exception {
        save(Instant.now().plusSeconds(3600));
        WebClient web = WebClient.builder().filter(new OAuthWebClientFilter(service(""))).build();

        var response = web.post().uri(baseUrl + "/api").bodyValue("hi")
                .retrieve().toBodilessEntity().block(Duration.ofSeconds(10));

        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(apiCalls).containsExactly("Bearer access-1 hi", "Bearer access-2 hi");
        assertThat(tokenRequests).hasSize(1);
    }

    @Test
    void logsInWithStateAndPkce() throws Exception {
        OAuthTokenService service = service("");
        MockMvc mvc = MockMvcBuilders.standaloneSetup(
                new OAuthLoginController(properties(""), new OAuthLogin(properties("")), service)).build();

        String location = mvc.perform(get("/oauth/login"))
                .andExpect(status().isFound()).andReturn().getResponse().getHeader("Location");
        Map<String, String> query = UriComponentsBuilder.fromUri(URI.create(location))
                .build().getQueryParams().toSingleValueMap();
        assertThat(query).containsEntry("response_type", "code")
                .containsEntry("code_challenge_method", "S256")
                .containsEntry("scope", "openid%20offline_access");

        mvc.perform(get("/callback").param("code", "c1").param("state", "wrong"))
                .andExpect(status().isBadRequest());
        assertThat(tokenRequests).isEmpty();

        mvc.perform(get("/callback").param("code", "c1")
                .param("state", query.get("state"))).andExpect(status().isOk());
        assertThat(service.accessToken()).isEqualTo("access-2");
        String verifier = tokenRequests.get(0).replaceAll(".*code_verifier=([^& ]+).*", "$1");
        assertThat(OAuthLogin.challenge(verifier)).isEqualTo(query.get("code_challenge"));

        mvc.perform(get("/callback").param("code", "c1")
                .param("state", query.get("state"))).andExpect(status().isBadRequest());
    }

    @Test
    void opensBrowserAtStartupOnlyWhenLoginIsNeeded() throws Exception {
        List<URI> opened = new ArrayList<>();
        OAuthLogin login = new OAuthLogin(properties(""));

        new OAuthBrowserLogin(login, service(""), opened::add).loginIfNeeded();
        assertThat(opened).hasSize(1);
        assertThat(opened.get(0).toString()).startsWith("https://provider.example/authorize?response_type=code");
        String state = UriComponentsBuilder.fromUri(opened.get(0)).build().getQueryParams().getFirst("state");
        assertThat(login.takeVerifier(state)).isNotNull();

        opened.clear();
        save(Instant.now()); // expired, but the refresh token still works
        new OAuthBrowserLogin(login, service(""), opened::add).loginIfNeeded();
        assertThat(opened).isEmpty();

        save(Instant.now());
        tokenStatus = 503;
        new OAuthBrowserLogin(login, service(""), opened::add).loginIfNeeded();
        assertThat(opened).isEmpty();
    }

    @Test
    void refusesLoginFromOtherComputers() throws Exception {
        MockMvc mvc = MockMvcBuilders.standaloneSetup(
                new OAuthLoginController(properties(""), new OAuthLogin(properties("")), service(""))).build();

        mvc.perform(get("/oauth/login").with(request -> {
            request.setRemoteAddr("192.168.1.20");
            return request;
        })).andExpect(status().isForbidden());
    }

    @Test
    void isOffUntilTokenUriIsSet() {
        var context = new ApplicationContextRunner()
                .withBean(ObjectMapper.class, () -> json)
                .withUserConfiguration(OAuthConfig.class, OAuthLoginController.class);

        context.run(app -> assertThat(app).hasNotFailed().doesNotHaveBean(OAuthTokenService.class));
        context.withPropertyValues("oauth.token-uri=" + baseUrl + "/token", "oauth.client-id=my-app",
                        "oauth.token-file=" + tokenFile())
                .run(app -> assertThat(app).hasNotFailed().hasSingleBean(OAuthTokenService.class)
                        .hasSingleBean(OAuthLoginController.class));
    }

    private OAuthTokenService service(String secret) {
        return new OAuthTokenService(new OAuthClient(properties(secret)), store(), Duration.ofSeconds(60));
    }

    private OAuthProperties properties(String secret) {
        return new OAuthProperties("https://provider.example/authorize", baseUrl + "/token", "my-app", secret,
                "http://localhost:8080/callback", "openid offline_access", tokenFile(),
                Duration.ofSeconds(60));
    }

    private OAuthTokenStore store() {
        return new OAuthTokenStore(tokenFile(), json);
    }

    private Path tokenFile() {
        return dir.resolve("tokens/oauth.json");
    }

    private void save(Instant expiresAt) throws Exception {
        store().save(new OAuthToken("access-1", "refresh-1", expiresAt));
    }
}
