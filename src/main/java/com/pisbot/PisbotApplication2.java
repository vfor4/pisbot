package com.pisbot;

import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.chat.response.StreamingChatResponseHandler;
import dev.langchain4j.model.openaiofficial.OpenAiOfficialResponsesStreamingChatModel;

import java.util.concurrent.CountDownLatch;


public class PisbotApplication2 {

    public static void main(String[] args) throws InterruptedException {
        var model = OpenAiOfficialResponsesStreamingChatModel.builder()
                .baseUrl("http://localhost:8080/v1")
                .apiKey("demo")
                .store(false)
                .modelName("gpt-5.5")
                .build();
        CountDownLatch latch = new CountDownLatch(1);

        model.chat("WHat blueway software company does",
                new StreamingChatResponseHandler() {
                    @Override
                    public void onPartialResponse(String token) {
                        System.out.print(token);
                    }

                    @Override
                    public void onCompleteResponse(ChatResponse response) {
                        System.out.println("\n[DONE]");
                        latch.countDown();
                    }

                    @Override
                    public void onError(Throwable error) {
                        error.printStackTrace();
                        latch.countDown();
                    }
                });

        latch.await(); // block main thread until onCompleteResponse or onError fires
    }
}
