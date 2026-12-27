package com.pisbot.oauth;

import java.time.Instant;

/** @param expiresAt null when the provider did not say */
record OAuthToken(String accessToken, String refreshToken, Instant expiresAt) {

    boolean isValidAt(Instant time) {
        return expiresAt == null || time.isBefore(expiresAt);
    }

    /** Keeps tokens out of logs. */
    @Override
    public String toString() {
        return "OAuthToken[expiresAt=" + expiresAt + "]";
    }
}
