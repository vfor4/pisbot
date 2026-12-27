package com.pisbot.claude;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Collections;
import java.util.List;
import java.util.Set;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import com.pisbot.oauth.LoginRequiredException;
import com.pisbot.oauth.OAuthException;
import com.pisbot.oauth.OAuthTokenService;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * Forwards Claude requests to {@code claude.upstream-url}. With OAuth turned on, it sends the logged-in
 * user's token in place of the caller's credentials. Otherwise callers send their own.
 */
@RestController
class ClaudeProxyController {

    private static final Logger log = LoggerFactory.getLogger(ClaudeProxyController.class);

    private static final Set<String> FORWARDED_REQUEST_HEADERS =
            Set.of("accept", "authorization", "content-type", "user-agent", "x-api-key");
    private static final Set<String> SKIPPED_RESPONSE_HEADERS =
            Set.of("connection", "content-length", "keep-alive", "trailer", "transfer-encoding", "upgrade");

    private static final Set<String> CREDENTIAL_HEADERS = Set.of("authorization", "x-api-key");

    private static final String ERROR = """
            {"type":"error","error":{"type":"api_error","message":"Lost the connection to upstream"}}""";
    private static final String LOGIN_NEEDED = """
            {"type":"error","error":{"type":"authentication_error","message":"Log in at /oauth/login first"}}""";
    private static final String TOKEN_FAILED = """
            {"type":"error","error":{"type":"api_error","message":"Could not get an OAuth token"}}""";

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    private final String upstreamUrl;
    private final String token;
    private final ObjectMapper json;
    private final OAuthTokenService oauth; // null when callers send their own credentials

    ClaudeProxyController(@Value("${claude.upstream-url}") String upstreamUrl,
                          @Value("${claude.token}") String token,
                          ObjectMapper json,
                          ObjectProvider<OAuthTokenService> oauth) {
        this.upstreamUrl = upstreamUrl;
        this.token = token;
        this.json = json;
        // The token belongs to our own provider, so it must never be sent to Anthropic.
        boolean anthropic = "api.anthropic.com".equalsIgnoreCase(URI.create(upstreamUrl).getHost());
        this.oauth = anthropic ? null : oauth.getIfAvailable();
        if (anthropic && oauth.getIfAvailable() != null) {
            log.warn("The OAuth token is not used, because claude.upstream-url is api.anthropic.com");
        }
    }

    @PostMapping("/v1/messages")
    void messages(@RequestBody byte[] body, HttpServletRequest request, HttpServletResponse response)
            throws IOException, InterruptedException {
        forward(changeBody(body), request, response);
    }

    @PostMapping("/v1/messages/count_tokens")
    void countTokens(@RequestBody byte[] body, HttpServletRequest request, HttpServletResponse response)
            throws IOException, InterruptedException {
        forward(body, request, response);
    }

    @GetMapping({"/v1/models", "/v1/models/{id}"})
    void models(HttpServletRequest request, HttpServletResponse response) throws IOException, InterruptedException {
        forward(null, request, response);
    }

    /** @param body null for a request without one */
    private void forward(byte[] body, HttpServletRequest request, HttpServletResponse response)
            throws IOException, InterruptedException {
        HttpResponse<InputStream> upstream;
        try {
            upstream = send(body, request);
        } catch (LoginRequiredException e) {
            log.warn("The proxy needs a new OAuth login: {}", e.getMessage());
            writeError(response, HttpServletResponse.SC_UNAUTHORIZED, LOGIN_NEEDED);
            return;
        } catch (OAuthException e) {
            log.error("Could not get an OAuth token", e);
            writeError(response, HttpServletResponse.SC_BAD_GATEWAY, TOKEN_FAILED);
            return;
        } catch (IOException e) {
            log.error("Claude upstream did not answer", e);
            writeError(response, HttpServletResponse.SC_BAD_GATEWAY, ERROR);
            return;
        }

        try (InputStream in = upstream.body()) {
            response.setStatus(upstream.statusCode());
            upstream.headers().map().forEach((name, values) -> {
                if (!name.startsWith(":") && !SKIPPED_RESPONSE_HEADERS.contains(name.toLowerCase())) {
                    values.forEach(value -> response.addHeader(name, value));
                }
            });
            OutputStream out = response.getOutputStream();
            byte[] buffer = new byte[8192];
            while (true) {
                int read;
                try {
                    read = in.read(buffer);
                } catch (IOException e) {
                    log.error("Claude upstream dropped the connection mid-reply", e);
                    out.write(("\n\nevent: error\ndata: " + ERROR + "\n\n").getBytes(StandardCharsets.UTF_8));
                    return;
                }
                if (read == -1) {
                    return;
                }
                out.write(buffer, 0, read);
                out.flush();
            }
        }
    }

    /** Sends the request, and retries once with a new token when upstream rejects the current one. */
    private HttpResponse<InputStream> send(byte[] body, HttpServletRequest request)
            throws IOException, InterruptedException {
        String accessToken = oauth == null ? null : oauth.accessToken();
        HttpResponse<InputStream> response = http.send(
                upstreamRequest(body, request, accessToken), HttpResponse.BodyHandlers.ofInputStream());
        if (accessToken == null || response.statusCode() != HttpServletResponse.SC_UNAUTHORIZED) {
            return response;
        }
        response.body().close();
        return http.send(upstreamRequest(body, request, oauth.refreshRejected(accessToken)),
                HttpResponse.BodyHandlers.ofInputStream());
    }

    private static void writeError(HttpServletResponse response, int status, String body) throws IOException {
        response.setStatus(status);
        response.setContentType("application/json");
        response.getWriter().write(body);
    }

    private HttpRequest upstreamRequest(byte[] body, HttpServletRequest request, String accessToken) {
        String query = request.getQueryString();
        URI uri = URI.create(upstreamUrl + request.getRequestURI() + (query == null ? "" : "?" + query));
        HttpRequest.Builder builder = HttpRequest.newBuilder(uri)
                .timeout(Duration.ofMinutes(10))
                .method(request.getMethod(), body == null
                        ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofByteArray(body));
        for (String name : Collections.list(request.getHeaderNames())) {
            String lower = name.toLowerCase();
            if (accessToken != null && CREDENTIAL_HEADERS.contains(lower)) {
                continue;
            }
            if (FORWARDED_REQUEST_HEADERS.contains(lower) || lower.startsWith("anthropic-")) {
                Collections.list(request.getHeaders(name)).forEach(value -> builder.header(name, value));
            }
        }
        if (accessToken != null) {
            builder.setHeader("Authorization", "Bearer " + accessToken);
        }
        return builder.build();
    }

    private byte[] changeBody(byte[] original) throws IOException {
        JsonNode parsed;
        try {
            parsed = json.readTree(original);
        } catch (IOException e) {
            return original;
        }
        if (!(parsed instanceof ObjectNode body)) {
            return original;
        }
        addSystem(body);
        return json.writeValueAsBytes(body);
    }

    private static void addSystem(ObjectNode body) {
        boolean callerCaches = body.findValue("cache_control") != null;
        ArrayNode system = systemBlocks(body);
        // A last block that is not an object is invalid, so upstream gets it unchanged and reports the error.
        if (!callerCaches && system.path(system.size() - 1) instanceof ObjectNode lastBlock) {
            addCacheMark(lastBlock);
            addCacheMark(body);
        }
    }

    private static ArrayNode systemBlocks(ObjectNode body) {
        JsonNode current = body.get("system");
        if (current instanceof ArrayNode blocks) {
            return blocks;
        }
        ArrayNode blocks = body.putArray("system");
        if (current != null && current.isTextual() && !current.asText().isBlank()) {
            addText(blocks, current.asText());
        }
        return blocks;
    }

    private static void addCacheMark(ObjectNode target) {
        target.putObject("cache_control").put("type", "ephemeral");
    }

    private static void addText(ArrayNode blocks, String text) {
        blocks.addObject().put("type", "text").put("text", text);
    }
}
