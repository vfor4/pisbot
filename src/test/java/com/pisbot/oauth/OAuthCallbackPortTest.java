package com.pisbot.oauth;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.CookieManager;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.web.util.UriComponentsBuilder;

/** Logs in on the main port and gets the callback on the port of the redirect URI. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Timeout(30)
class OAuthCallbackPortTest {

    @TempDir
    static Path dir;

    private static HttpServer provider;
    private static int callbackPort;

    @MockitoBean
    OAuthBrowserLogin browserLogin; // keeps the test from opening a real browser

    @LocalServerPort
    private int port;

    @DynamicPropertySource
    static void configure(DynamicPropertyRegistry registry) throws IOException {
        provider = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        provider.createContext("/token", exchange -> {
            exchange.getRequestBody().readAllBytes();
            byte[] body = "{\"access_token\":\"access-1\"}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        provider.start();
        try (ServerSocket socket = new ServerSocket(0)) {
            callbackPort = socket.getLocalPort();
        }
        registry.add("oauth.authorization-uri", () -> "https://provider.example/authorize");
        registry.add("oauth.token-uri", () -> "http://127.0.0.1:" + provider.getAddress().getPort() + "/token");
        registry.add("oauth.client-id", () -> "my-app");
        registry.add("oauth.redirect-uri", () -> "http://localhost:" + callbackPort + "/callback");
        registry.add("oauth.token-file", () -> dir.resolve("token.json"));
    }

    @AfterAll
    static void stopProvider() {
        provider.stop(0);
    }

    @Test
    void receivesCallbackOnItsOwnPort() throws Exception {
        HttpClient browser = HttpClient.newBuilder().cookieHandler(new CookieManager()).build();

        HttpResponse<String> login = get(browser, "http://localhost:" + port + "/oauth/login");
        assertThat(login.statusCode()).isEqualTo(302);
        String state = UriComponentsBuilder.fromUriString(login.headers().firstValue("Location").orElseThrow())
                .build().getQueryParams().getFirst("state");
        HttpResponse<String> callback = get(browser,
                "http://localhost:" + callbackPort + "/callback?code=c1&state=" + state);

        assertThat(callback.statusCode()).isEqualTo(200);
        assertThat(callback.body()).startsWith("Logged in");
        assertThat(Files.readString(dir.resolve("token.json"))).contains("access-1");
    }

    private static HttpResponse<String> get(HttpClient client, String uri) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create(uri)).timeout(Duration.ofSeconds(10)).build();
        return client.send(request, HttpResponse.BodyHandlers.ofString());
    }
}
