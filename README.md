## PisBot

PisBot is a Spring Boot proxy for the Claude API.

### Start it

You need Java 21. In the project folder, run:

```bash
./mvnw spring-boot:run
```

It listens on `http://localhost:8080`.

### Send another app's Claude traffic through PisBot

Set the other app's Claude base URL to `http://localhost:8080`. PisBot forwards these requests to `claude.upstream-url`: `POST /v1/messages`, `POST /v1/messages/count_tokens`, `GET /v1/models` and `GET /v1/models/{id}`. Without an OAuth2 login, the app must send its own credentials.

With the OAuth2 login below turned on, PisBot replaces the caller's credentials with your access token. Set `claude.upstream-url` to the API that accepts your provider's tokens. The token is never sent to `api.anthropic.com`.

PisBot only accepts connections from this computer (`server.address`), because anyone who can reach it can use your login.

### Log in to an OAuth2 provider

1. Register `http://localhost:54549/callback` with the provider, fill in the `oauth` section in `application.yaml` and restart the backend. The app opens port 54549 for this callback itself.
2. Log in once on the provider's page that opens in the browser at startup. If none opens, or to log in again later, go to [http://localhost:8080/oauth/login](http://localhost:8080/oauth/login) on the same computer.

The token is saved in `~/.pisbot/oauth-token.json` and refreshed automatically. To use it in code, add the filter to a `WebClient`:

```java
WebClient.builder().filter(new OAuthWebClientFilter(oAuthTokenService)).build();
```

### Run the tests

```bash
./mvnw test
```

To test the whole app against a fake OAuth2 provider and a fake Claude API, run this (it needs Python 3 and curl, and ports 8080, 54549 and 9911 free):

```bash
dev/smoke-test.sh
```

It uses a temporary token file, so your saved login is not touched. To try things by hand, start only the fake server with `python3 dev/fake_server.py`; the options that point PisBot at it are in `dev/smoke-test.sh`.
