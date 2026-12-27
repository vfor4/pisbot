package com.pisbot.oauth;

import java.io.IOException;
import java.net.URI;
import java.util.List;
import java.util.function.Consumer;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;

/** Opens the provider's authorize URL in the browser at startup when there is no usable token. */
class OAuthBrowserLogin {

    private static final Logger log = LoggerFactory.getLogger(OAuthBrowserLogin.class);

    private final OAuthLogin login;
    private final OAuthTokenService tokens;
    private final Consumer<URI> browser;

    OAuthBrowserLogin(OAuthLogin login, OAuthTokenService tokens, Consumer<URI> browser) {
        this.login = login;
        this.tokens = tokens;
        this.browser = browser;
    }

    @EventListener(ApplicationReadyEvent.class)
    void loginIfNeeded() {
        try {
            tokens.accessToken();
        } catch (LoginRequiredException e) {
            URI authorizeUrl = login.start();
            log.info("Login needed. If no browser opens, go to {}", authorizeUrl);
            browser.accept(authorizeUrl);
        } catch (OAuthException e) {
            log.warn("Could not check the OAuth token at startup", e);
        }
    }

    static void openInBrowser(URI page) {
        String os = System.getProperty("os.name").toLowerCase();
        List<String> command = os.startsWith("windows")
                ? List.of("rundll32", "url.dll,FileProtocolHandler", page.toString())
                : List.of(os.contains("mac") ? "open" : "xdg-open", page.toString());
        try {
            new ProcessBuilder(command)
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                    .redirectError(ProcessBuilder.Redirect.DISCARD)
                    .start();
        } catch (IOException e) {
            log.warn("Could not open a browser: {}", e.getMessage());
        }
    }
}
