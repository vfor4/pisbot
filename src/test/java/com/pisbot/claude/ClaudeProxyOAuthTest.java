package com.pisbot.claude;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.pisbot.oauth.LoginRequiredException;
import com.pisbot.oauth.OAuthException;
import com.pisbot.oauth.OAuthTokenService;
import com.sun.net.httpserver.HttpServer;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

@Timeout(30)
class ClaudeProxyOAuthTest {

    private final OAuthTokenService tokens = mock(OAuthTokenService.class);
    private final List<String> credentials = new CopyOnWriteArrayList<>();
    private HttpServer upstream;

    @BeforeEach
    void start() throws Exception {
        upstream = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        upstream.createContext("/", exchange -> {
            exchange.getRequestBody().readAllBytes();
            String authorization = exchange.getRequestHeaders().getFirst("Authorization");
            credentials.add(authorization + " " + exchange.getRequestHeaders().getFirst("x-api-key"));
            exchange.sendResponseHeaders("Bearer good".equals(authorization) ? 200 : 401, -1);
            exchange.close();
        });
        upstream.start();
    }

    @AfterEach
    void stop() {
        upstream.stop(0);
    }

    @Test
    void sendsTokenInPlaceOfCallerCredentials() throws Exception {
        when(tokens.accessToken()).thenReturn("good");

        assertThat(call().getStatus()).isEqualTo(200);
        assertThat(credentials).containsExactly("Bearer good null");
    }

    @Test
    void retriesOnceWithNewTokenAfter401() throws Exception {
        when(tokens.accessToken()).thenReturn("old");
        when(tokens.refreshRejected("old")).thenReturn("good");

        assertThat(call().getStatus()).isEqualTo(200);
        assertThat(credentials).containsExactly("Bearer old null", "Bearer good null");
    }

    @Test
    void passesOnTheSecond401() throws Exception {
        when(tokens.accessToken()).thenReturn("old");
        when(tokens.refreshRejected("old")).thenReturn("also-bad");

        assertThat(call().getStatus()).isEqualTo(401);
        assertThat(credentials).hasSize(2);
    }

    @Test
    void saysWhenLoginIsNeededOrTheTokenRequestFails() throws Exception {
        when(tokens.accessToken()).thenThrow(new LoginRequiredException("Not logged in"));
        MockHttpServletResponse response = call();
        assertThat(response.getStatus()).isEqualTo(401);
        assertThat(response.getContentAsString()).contains("/oauth/login");

        reset(tokens);
        when(tokens.accessToken()).thenThrow(new OAuthException("down"));
        assertThat(call().getStatus()).isEqualTo(502);
        assertThat(credentials).isEmpty();
    }

    @Test
    void neverUsesTokenForAnthropic() {
        controller("https://api.anthropic.com");
        verifyNoInteractions(tokens);
        assertThat(controller("https://api.anthropic.com")).extracting("oauth").isNull();
    }

    private MockHttpServletResponse call() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/v1/messages");
        request.setServletPath("/v1/messages");
        request.addHeader("Authorization", "Bearer caller");
        request.addHeader("x-api-key", "caller-key");
        MockHttpServletResponse response = new MockHttpServletResponse();
        controller("http://127.0.0.1:" + upstream.getAddress().getPort()).messages("{}".getBytes(), request, response);
        return response;
    }

    private ClaudeProxyController controller(String upstreamUrl) {
        StaticListableBeanFactory beans = new StaticListableBeanFactory();
        beans.addBean("tokens", tokens);
        return new ClaudeProxyController(upstreamUrl, "", new ObjectMapper(),
                beans.getBeanProvider(OAuthTokenService.class));
    }
}
