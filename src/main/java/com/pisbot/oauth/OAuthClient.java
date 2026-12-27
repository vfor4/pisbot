package com.pisbot.oauth;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

/** Calls the provider's token endpoint. */
class OAuthClient {

    private record TokenResponse(
            @JsonProperty("access_token") String accessToken,
            @JsonProperty("refresh_token") String refreshToken,
            @JsonProperty("expires_in") Long expiresIn) {}

    private record ErrorResponse(String error) {}

    private final OAuthProperties properties;
    private final RestClient http;

    OAuthClient(OAuthProperties properties) {
        this.properties = properties;
        var requests = new JdkClientHttpRequestFactory(
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build());
        requests.setReadTimeout(Duration.ofSeconds(30));
        this.http = RestClient.builder().requestFactory(requests).build();
    }

    OAuthToken exchangeCode(String code, String codeVerifier, String state) {
        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("grant_type", "authorization_code");
        form.add("code", code);
        form.add("redirect_uri", properties.redirectUri());
        form.add("client_id", properties.clientId());
        form.add("code_verifier", codeVerifier);
        form.add("state", state);
        return requestToken(form, null);
    }

    OAuthToken refresh(String refreshToken) {
        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("grant_type", "refresh_token");
        form.add("refresh_token", refreshToken);
        return requestToken(form, refreshToken);
    }

    private OAuthToken requestToken(MultiValueMap<String, String> form, String currentRefreshToken) {
        boolean publicClient = properties.clientSecret().isEmpty();
        if (publicClient) {
            form.set("client_id", properties.clientId());
        }
        Instant requestedAt = Instant.now();
        TokenResponse response;
        try {
            response = http.post()
                    .uri(properties.tokenUri())
                    .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                    .accept(MediaType.APPLICATION_JSON)
                    .headers(headers -> {
                        if (!publicClient) {
                            headers.setBasicAuth(encode(properties.clientId()), encode(properties.clientSecret()));
                        }
                    })
                    .body(form)
                    .retrieve()
                    .body(TokenResponse.class);
        } catch (RestClientResponseException e) {
            if ("invalid_grant".equals(errorCode(e))) {
                throw new LoginRequiredException("The code or refresh token is expired, revoked or already used");
            }
            // The response body is left out because it may contain secrets.
            throw new OAuthException("The token endpoint returned HTTP " + e.getStatusCode().value());
        } catch (RestClientException e) {
            throw new OAuthException("The token request failed", e);
        }
        if (response == null || response.accessToken() == null) {
            throw new OAuthException("The token endpoint did not return an access token");
        }
        return new OAuthToken(
                response.accessToken(),
                // No new refresh token means the current one stays in use.
                response.refreshToken() != null ? response.refreshToken() : currentRefreshToken,
                response.expiresIn() == null ? null : requestedAt.plusSeconds(response.expiresIn()));
    }

    private static String errorCode(RestClientResponseException e) {
        try {
            ErrorResponse body = e.getResponseBodyAs(ErrorResponse.class);
            return body == null ? null : body.error();
        } catch (RuntimeException notJson) {
            return null;
        }
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }
}
