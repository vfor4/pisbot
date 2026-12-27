package com.pisbot.claude;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "chatgpt.token=test")
@Timeout(30)
class ClaudeProxyControllerTest {

    private static HttpServer upstream;
    private static volatile HttpHandler handler;

    @LocalServerPort
    private int port;

    @DynamicPropertySource
    static void startUpstream(DynamicPropertyRegistry registry) throws IOException {
        upstream = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        upstream.createContext("/", exchange -> handler.handle(exchange));
        upstream.start();
        registry.add("claude.upstream-url", () -> "http://127.0.0.1:" + upstream.getAddress().getPort());
    }

    @AfterAll
    static void stopUpstream() {
        upstream.stop(0);
    }

    @Test
    void forwardsRequestAndStreamsEventsAsTheyArrive() throws Exception {
        CountDownLatch firstEventSeen = new CountDownLatch(1);
        String[] seen = new String[2];
        Headers[] headers = new Headers[1];
        handler = exchange -> {
            seen[0] = exchange.getRequestURI().toString();
            seen[1] = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            headers[0] = exchange.getRequestHeaders();
            exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
            exchange.getResponseHeaders().set("request-id", "req_1");
            exchange.sendResponseHeaders(200, 0);
            exchange.getResponseBody().write("data: 1\n\n".getBytes());
            exchange.getResponseBody().flush();
            try {
                // Finish only after the client has the first event, which proves nothing is buffered.
                if (firstEventSeen.await(10, TimeUnit.SECONDS)) {
                    exchange.getResponseBody().write("data: 2\n\n".getBytes());
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            exchange.close();
        };

        HttpResponse<InputStream> response = send("/v1/messages?beta=true");
        try (InputStream body = response.body()) {
            assertThat(new String(body.readNBytes(9))).isEqualTo("data: 1\n\n");
            firstEventSeen.countDown();
            assertThat(new String(body.readAllBytes())).isEqualTo("data: 2\n\n");
        }

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.headers().firstValue("content-type")).hasValueSatisfying(
                type -> assertThat(type).startsWith("text/event-stream"));
        assertThat(response.headers().firstValue("request-id")).hasValue("req_1");
        assertThat(seen[0]).isEqualTo("/v1/messages?beta=true");
        assertThat(seen[1]).startsWith("{\"text\":\"xin chào\",\"system\":[");
        assertThat(headers[0].getFirst("x-api-key")).isEqualTo("caller-key");
        assertThat(headers[0].getFirst("anthropic-version")).isEqualTo("2026-10-21");
        assertThat(headers[0].containsKey("Cookie")).isFalse();
    }

    @Test
    void addsCacheMarksToTheSystemPromptAndTheChat() throws Exception {
        String mark = "\"cache_control\":{\"type\":\"ephemeral\"}";
        String marked = "{\"system\":[{\"type\":\"text\",\"text\":\"mine\"," + mark + "}]," + mark + "}";

        assertThat(forwardedBody("{\"system\":\"mine\"}")).isEqualTo(marked);
        assertThat(forwardedBody("{\"system\":[{\"type\":\"text\",\"text\":\"mine\"}]}")).isEqualTo(marked);
    }

    @Test
    void addsNoCacheMarksWithoutASystemPromptOrWhenTheCallerHasOne() throws Exception {
        assertThat(forwardedBody("{}")).isEqualTo("{\"system\":[]}");
        String own = "{\"system\":[{\"type\":\"text\",\"text\":\"mine\",\"cache_control\":{\"type\":\"ephemeral\"}}]}";
        assertThat(forwardedBody(own)).isEqualTo(own);
    }

    @Test
    void keepsUnknownFieldsAndBodiesThatAreNotJsonObjects() throws Exception {
        assertThat(forwardedBody("{\"new_field\":{\"a\":[1,null]}}")).startsWith("{\"new_field\":{\"a\":[1,null]},");
        assertThat(forwardedBody("not json")).isEqualTo("not json");
        assertThat(forwardedBody("[1, 2]")).isEqualTo("[1, 2]");
    }

    @Test
    void passesInvalidSystemBlocksToUpstreamUnchanged() throws Exception {
        assertThat(forwardedBody("{\"system\":[\"mine\"]}")).isEqualTo("{\"system\":[\"mine\"]}");
    }

    @Test
    void forwardsTokenCountsWithTheBodyUnchanged() throws Exception {
        String body = "{ \"system\": \"mine\" }";
        assertThat(seenByUpstream("POST", "/v1/messages/count_tokens?beta=true", body))
                .isEqualTo("POST /v1/messages/count_tokens?beta=true " + body);
    }

    @Test
    void forwardsModelRequests() throws Exception {
        assertThat(seenByUpstream("GET", "/v1/models?limit=5&after_id=a%20b", ""))
                .isEqualTo("GET /v1/models?limit=5&after_id=a%20b ");
        assertThat(seenByUpstream("GET", "/v1/models/some%20model", ""))
                .isEqualTo("GET /v1/models/some%20model ");
    }

    private String seenByUpstream(String method, String path, String body) throws Exception {
        String[] seen = new String[1];
        handler = exchange -> {
            seen[0] = exchange.getRequestMethod() + " " + exchange.getRequestURI() + " "
                    + new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, 2);
            exchange.getResponseBody().write("{}".getBytes());
            exchange.close();
        };
        HttpResponse<InputStream> response = send(method, path, body);
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(new String(response.body().readAllBytes())).isEqualTo("{}");
        return seen[0];
    }

    private String forwardedBody(String body) throws Exception {
        String[] seen = new String[1];
        handler = exchange -> {
            seen[0] = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, -1);
            exchange.close();
        };
        assertThat(send("/v1/messages", body).statusCode()).isEqualTo(200);
        return seen[0];
    }

    @Test
    void passesUpstreamErrorsThrough() throws Exception {
        handler = exchange -> {
            exchange.getRequestBody().readAllBytes();
            exchange.getResponseHeaders().set("retry-after", "7");
            exchange.sendResponseHeaders(429, 4);
            exchange.getResponseBody().write("busy".getBytes());
            exchange.close();
        };

        HttpResponse<InputStream> response = send("/v1/messages");

        assertThat(response.statusCode()).isEqualTo(429);
        assertThat(response.headers().firstValue("retry-after")).hasValue("7");
        assertThat(new String(response.body().readAllBytes())).isEqualTo("busy");
    }

    @Test
    void returnsBadGatewayWhenUpstreamDropsBeforeReplying() throws Exception {
        handler = exchange -> exchange.close();

        assertThat(send("/v1/messages").statusCode()).isEqualTo(502);
    }

    @Test
    void reportsCutOffStreamAsErrorEvent() throws Exception {
        handler = exchange -> {
            exchange.getRequestBody().readAllBytes();
            exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
            exchange.sendResponseHeaders(200, 100);
            exchange.getResponseBody().write("data: 1\n\n".getBytes());
            exchange.getResponseBody().flush();
            exchange.close();
        };

        HttpResponse<InputStream> response = send("/v1/messages");

        assertThat(new String(response.body().readAllBytes()))
                .startsWith("data: 1\n\n")
                .contains("event: error\ndata: {\"type\":\"error\"");
    }

    private HttpResponse<InputStream> send(String path) throws Exception {
        return send(path, "{\"text\":\"xin chào\"}");
    }

    private HttpResponse<InputStream> send(String path, String body) throws Exception {
        return send("POST", path, body);
    }

    private HttpResponse<InputStream> send(String method, String path, String body) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .timeout(Duration.ofSeconds(15))
                .header("Content-Type", "application/json")
                .header("x-api-key", "caller-key")
                .header("anthropic-version", "2026-10-21")
                .header("Cookie", "session=private")
                .method(method, HttpRequest.BodyPublishers.ofString(body))
                .build();
        return HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofInputStream());
    }
}
