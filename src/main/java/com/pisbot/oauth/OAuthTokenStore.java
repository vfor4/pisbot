package com.pisbot.oauth;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Optional;

/** Keeps the token in a file, so a restart does not need a new login. */
class OAuthTokenStore {

    private final Path file;
    private final ObjectMapper json;

    OAuthTokenStore(Path file, ObjectMapper json) {
        this.file = file.toAbsolutePath();
        this.json = json;
    }

    Optional<OAuthToken> load() {
        if (!Files.exists(file)) {
            return Optional.empty();
        }
        try {
            return Optional.of(json.readValue(Files.readAllBytes(file), OAuthToken.class));
        } catch (IOException e) {
            // The cause is left out because a parse error can quote the file's contents.
            throw new OAuthException("Could not read the OAuth token file " + file);
        }
    }

    void save(OAuthToken token) throws IOException {
        Files.createDirectories(file.getParent());
        // createTempFile makes the file readable by its owner only, and the move is all-or-nothing.
        Path temp = Files.createTempFile(file.getParent(), "oauth-token", ".tmp");
        try {
            Files.write(temp, json.writeValueAsBytes(token));
            Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temp);
        }
    }
}
