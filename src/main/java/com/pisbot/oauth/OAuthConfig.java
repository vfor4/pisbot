package com.pisbot.oauth;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.util.Set;
import org.apache.catalina.connector.Connector;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.web.embedded.tomcat.TomcatServletWebServerFactory;
import org.springframework.boot.web.server.WebServerFactoryCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
@ConditionalOnProperty("oauth.token-uri")
@EnableConfigurationProperties(OAuthProperties.class)
class OAuthConfig {

    @Bean
    OAuthTokenService oAuthTokenService(OAuthProperties properties, ObjectMapper json) {
        return new OAuthTokenService(
                new OAuthClient(properties),
                new OAuthTokenStore(properties.tokenFile(), json),
                properties.refreshBefore());
    }

    @Bean
    OAuthLogin oAuthLogin(OAuthProperties properties) {
        return new OAuthLogin(properties);
    }

    /** Also listens on the port of a local redirect-uri, so the login callback can have a port of its own. */
    @Bean
    WebServerFactoryCustomizer<TomcatServletWebServerFactory> oAuthCallbackPort(
            OAuthProperties properties, @Value("${server.port:8080}") int serverPort) {
        URI redirect = URI.create(properties.redirectUri());
        boolean local = Set.of("localhost", "127.0.0.1").contains(String.valueOf(redirect.getHost()));
        return tomcat -> {
            if (local && redirect.getPort() > 0 && redirect.getPort() != serverPort) {
                Connector connector = new Connector();
                connector.setPort(redirect.getPort());
                connector.setProperty("address", "127.0.0.1"); // not reachable from other computers
                tomcat.addAdditionalTomcatConnectors(connector);
            }
        };
    }

    @Bean
    @ConditionalOnProperty("oauth.authorization-uri")
    OAuthBrowserLogin oAuthBrowserLogin(OAuthLogin login, OAuthTokenService tokens) {
        return new OAuthBrowserLogin(login, tokens, OAuthBrowserLogin::openInBrowser);
    }
}
