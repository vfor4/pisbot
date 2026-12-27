package com.pisbot.oauth;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.web.util.UriComponentsBuilder;

/** Authorization code flow with PKCE. Remembers each started login until its callback arrives. */
class OAuthLogin {

    private static final int MAX_PENDING = 10;
    private static final SecureRandom RANDOM = new SecureRandom();

    private final OAuthProperties properties;
    private final Map<String, String> verifiersByState = new LinkedHashMap<>() {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, String> eldest) {
            return size() > MAX_PENDING;
        }
    };

    OAuthLogin(OAuthProperties properties) {
        this.properties = properties;
    }

    URI start() {
        String state = randomValue();
        String verifier = randomValue();
        synchronized (verifiersByState) {
            verifiersByState.put(state, verifier);
        }

        Map<String, String> query = new LinkedHashMap<>();
        query.put("response_type", "code");
        query.put("client_id", properties.clientId());
        query.put("state", state);
        query.put("scope", properties.scope());
        query.put("redirect_uri", properties.redirectUri());
        query.put("code_challenge", challenge(verifier));
        query.put("code_challenge_method", "S256");
        UriComponentsBuilder uri = UriComponentsBuilder.fromUriString(properties.authorizationUri());
        query.keySet().forEach(name -> uri.queryParam(name, "{" + name + "}"));
        return uri.encode().buildAndExpand(query).toUri();
    }

    /** Ends the login with this state and returns its verifier, or null when there is no such login. */
    String takeVerifier(String state) {
        synchronized (verifiersByState) {
            return verifiersByState.remove(state);
        }
    }

    static String challenge(String verifier) {
        try {
            return base64Url(MessageDigest.getInstance("SHA-256")
                    .digest(verifier.getBytes(StandardCharsets.US_ASCII)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e); // every Java platform has SHA-256
        }
    }

    private static String randomValue() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return base64Url(bytes);
    }

    private static String base64Url(byte[] bytes) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }
}
