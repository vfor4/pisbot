package com.pisbot.proxy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.pisbot.proxy.dto.ChatCompletionRequest;
import com.pisbot.proxy.dto.ResponsesRequest;
import dev.langchain4j.model.chat.request.ChatRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;
import reactor.core.publisher.Flux;

import java.io.IOException;
import java.util.List;

@RestController
@RequestMapping("/v1")
public class OpenAiProxyController {

    private final WebClient webClient = WebClient.builder()
            .baseUrl("https://chatgpt.com")
            .build();

    private static final String BEARER_TOKEN = "Bearer eyJhbGciOiJSUzI1NiIsImtpZCI6IldjNzdXREtWTkN2N1ZYSGxqZUhzZjZZUjFhM3I3MmxYMnhJdG9zaVF4NHciLCJ0eXAiOiJKV1QifQ.eyJhdWQiOlsiaHR0cHM6Ly9hcGkub3BlbmFpLmNvbS92MSJdLCJjbGllbnRfaWQiOiJhcHBfRU1vYW1FRVo3M2YwQ2tYYVhwN2hyYW5uIiwiaHR0cHM6Ly9hcGkub3BlbmFpLmNvbS9hdXRoIjp7ImNoYXRncHRfYWNjb3VudF9pZCI6IjdiY2NiNzg2LWFlMDMtNGU3MC05NTc4LTIwNjNmZmQwZDYzMyIsImNoYXRncHRfYWNjb3VudF91c2VyX2lkIjoidXNlci1nNWdpNW5zS0phMUo0eUx5c2lkQXcxTVFfXzdiY2NiNzg2LWFlMDMtNGU3MC05NTc4LTIwNjNmZmQwZDYzMyIsImNoYXRncHRfY29tcHV0ZV9yZXNpZGVuY3kiOiJub19jb25zdHJhaW50IiwiY2hhdGdwdF9wbGFuX3R5cGUiOiJmcmVlIiwiY2hhdGdwdF91c2VyX2lkIjoidXNlci1nNWdpNW5zS0phMUo0eUx5c2lkQXcxTVEiLCJsb2NhbGhvc3QiOnRydWUsInVzZXJfaWQiOiJ1c2VyLWc1Z2k1bnNLSmExSjR5THlzaWRBdzFNUSJ9LCJodHRwczovL2FwaS5vcGVuYWkuY29tL3Byb2ZpbGUiOnsiZW1haWwiOiJ0cmFuZGFuZ3Z1MjcwOEBnbWFpbC5jb20iLCJlbWFpbF92ZXJpZmllZCI6dHJ1ZX0sImlzcyI6Imh0dHBzOi8vYXV0aC5vcGVuYWkuY29tIiwicHdkX2F1dGhfdGltZSI6MTc4MDkzMzk4NDY1MCwic2NwIjpbIm9wZW5pZCIsInByb2ZpbGUiLCJlbWFpbCIsIm9mZmxpbmVfYWNjZXNzIiwiYXBpLmNvbm5lY3RvcnMucmVhZCIsImFwaS5jb25uZWN0b3JzLmludm9rZSJdLCJzZXNzaW9uX2lkIjoiYXV0aHNlc3NfZldGdmVqaWZuYk44N1YxNklHek5PR0k3Iiwic2wiOnRydWUsInN1YiI6Imdvb2dsZS1vYXV0aDJ8MTAwNTc1NDIyMzA3MzEzNTYzNzIyIiwiaWF0IjoxNzg0MzUyMDcyLCJleHAiOjE3ODUyMTYwNzIsImp0aSI6IjA2ZmZlYzY0ODljYjRiOTM5YjczNzQ1ZDA1YjYyMDg5IiwibmJmIjoxNzg0MzUyMDcyfQ.aIp23g2gOnqL6KBUvtBEc3wSgga543OJE76dwfG5WWDSmnwrikAQVuVI55Sz11uFihY6GeKhcTGno2UORwh9NHc9LDVSayVlH6UA4yjTybT7BiuR8fGS5nAVFivKWy6v1YrGEKjbcTaKVfAWmMROTdqj39pFOijkUxVIVagvB73XW1_KJNOkDZL3K1jzkGjECSOSJnidMLmGZ7T6ku0AK7w4BGXj_5_-tqkNFYAjWXu81AOHH1Zgnr07WmLaq6YFFoiK6PoCm0tsz77ygdRpRqmHhQkT0mVH7bkFv27vKu3aD32VbDVi9kUGLoCrj9e2Nqv-XYZHe53A7fEPOPpq0w";
    private static final Logger log = LoggerFactory.getLogger(OpenAiProxyController.class);

    @PostMapping("/responses")
    public Flux<ServerSentEvent<String>> proxyChat(@RequestBody ResponsesRequest chatRequest) throws Exception {
        return webClient.post()
                .uri("/backend-api/codex/responses")
                .header("Authorization", BEARER_TOKEN)
                .header("Content-Type", "application/json")
                .bodyValue(chatRequest)
                .retrieve()
                .bodyToFlux(new ParameterizedTypeReference<>() {});
    }
}