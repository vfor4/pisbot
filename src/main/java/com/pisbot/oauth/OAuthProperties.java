package com.pisbot.oauth;

import java.nio.file.Path;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * @param clientSecret  empty for a public client
 * @param redirectUri   the app also listens on this port when the host is localhost
 * @param refreshBefore how long before expiry an access token is replaced
 */
@ConfigurationProperties("oauth")
public record OAuthProperties(
        String authorizationUri,
        String tokenUri,
        String clientId,
        @DefaultValue("") String clientSecret,
        @DefaultValue("http://localhost:54549/callback") String redirectUri,
        @DefaultValue("") String scope,
        Path tokenFile,
        @DefaultValue("180s") Duration refreshBefore
) {
    public OAuthProperties {
        if (tokenFile == null) {
            tokenFile = Path.of(System.getProperty("user.home"), ".pisbot", "oauth-token.json");
        }
    }
}
