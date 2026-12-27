package com.pisbot.oauth;

import jakarta.servlet.http.HttpServletRequest;
import java.net.InetAddress;
import java.net.UnknownHostException;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** Receives the login callback, and lets the user start a new login by hand. */
@ConditionalOnProperty("oauth.token-uri")
@RestController
class OAuthLoginController {

    private final OAuthProperties properties;
    private final OAuthLogin login;
    private final OAuthTokenService tokens;

    OAuthLoginController(OAuthProperties properties, OAuthLogin login, OAuthTokenService tokens) {
        this.properties = properties;
        this.login = login;
        this.tokens = tokens;
    }

    @GetMapping("/oauth/login")
    ResponseEntity<Void> login(HttpServletRequest request) throws UnknownHostException {
        // Whoever logs in sets the account the whole app uses, so allow this computer only.
        if (!InetAddress.getByName(request.getRemoteAddr()).isLoopbackAddress()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        }
        if (properties.authorizationUri() == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "oauth.authorization-uri is not set");
        }
        return ResponseEntity.status(HttpStatus.FOUND).location(login.start()).build();
    }

    @GetMapping("/callback")
    String callback(
            @RequestParam(required = false) String code,
            @RequestParam(required = false) String state) {
        String verifier = login.takeVerifier(state);
        if (verifier == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown login attempt");
        }
        if (code == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "The provider did not approve the login");
        }
        try {
            tokens.login(code, verifier, state);
        } catch (OAuthException e) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "The login could not be completed", e);
        }
        return "Logged in. You can close this page.";
    }
}
