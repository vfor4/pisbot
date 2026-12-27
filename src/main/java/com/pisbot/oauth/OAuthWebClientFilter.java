package com.pisbot.oauth;

import org.springframework.http.HttpStatus;
import org.springframework.web.reactive.function.client.ClientRequest;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.ExchangeFilterFunction;
import org.springframework.web.reactive.function.client.ExchangeFunction;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

/** Adds the access token to WebClient requests, and retries once with a new token after a 401. */
public class OAuthWebClientFilter implements ExchangeFilterFunction {

    private final OAuthTokenService tokens;

    public OAuthWebClientFilter(OAuthTokenService tokens) {
        this.tokens = tokens;
    }

    @Override
    public Mono<ClientResponse> filter(ClientRequest request, ExchangeFunction next) {
        return Mono.fromCallable(tokens::accessToken)
                .subscribeOn(Schedulers.boundedElastic())
                .flatMap(token -> next.exchange(withToken(request, token)).flatMap(response -> {
                    if (response.statusCode().value() != HttpStatus.UNAUTHORIZED.value()) {
                        return Mono.just(response);
                    }
                    return response.releaseBody()
                            .then(Mono.fromCallable(() -> tokens.refreshRejected(token))
                                    .subscribeOn(Schedulers.boundedElastic()))
                            .flatMap(newToken -> next.exchange(withToken(request, newToken)));
                }));
    }

    private static ClientRequest withToken(ClientRequest request, String token) {
        return ClientRequest.from(request).headers(headers -> headers.setBearerAuth(token)).build();
    }
}
