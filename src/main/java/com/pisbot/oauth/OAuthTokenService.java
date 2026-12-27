package com.pisbot.oauth;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.locks.ReentrantLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Hands out a valid access token and refreshes it when needed. Only one refresh runs at a time,
 * because many providers accept each refresh token once. Calls can block on the network.
 */
public class OAuthTokenService {

    private static final Logger log = LoggerFactory.getLogger(OAuthTokenService.class);

    private final OAuthClient client;
    private final OAuthTokenStore store;
    private final Duration refreshBefore;
    private final ReentrantLock lock = new ReentrantLock();
    private volatile OAuthToken current;

    OAuthTokenService(OAuthClient client, OAuthTokenStore store, Duration refreshBefore) {
        this.client = client;
        this.store = store;
        this.refreshBefore = refreshBefore;
    }

    /** Returns an access token, refreshing it first if it is about to expire. */
    public String accessToken() {
        OAuthToken token = current;
        return token != null && isFresh(token) ? token.accessToken() : refreshUnlessReplaced(null);
    }

    /** Call this after a 401. Returns a new token, or the one another thread already fetched. */
    public String refreshRejected(String rejectedAccessToken) {
        return refreshUnlessReplaced(rejectedAccessToken);
    }

    void login(String code, String codeVerifier, String state) {
        OAuthToken token = client.exchangeCode(code, codeVerifier, state);
        lock.lock();
        try {
            use(token);
        } finally {
            lock.unlock();
        }
    }

    private String refreshUnlessReplaced(String rejected) {
        lock.lock();
        try {
            if (current == null) {
                current = store.load().orElseThrow(() -> new LoginRequiredException("Not logged in"));
            }
            if (isFresh(current) && !current.accessToken().equals(rejected)) {
                return current.accessToken();
            }
            if (current.refreshToken() == null) {
                throw new LoginRequiredException("The access token ended and there is no refresh token");
            }
            use(client.refresh(current.refreshToken()));
            return current.accessToken();
        } finally {
            lock.unlock();
        }
    }

    private void use(OAuthToken token) {
        current = token;
        try {
            store.save(token);
        } catch (IOException e) {
            // The token still works in memory, so keep serving requests.
            log.error("Could not save the OAuth token; a restart may need a new login", e);
        }
    }

    private boolean isFresh(OAuthToken token) {
        return token.isValidAt(Instant.now().plus(refreshBefore));
    }
}
