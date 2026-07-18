package com.pisbot.proxy.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record ResponsesRequest(
        String model,
        List<InputMessage> input,
        Boolean stream,
        Boolean store
) {

    public record InputMessage(
            String role,
            List<ContentPart> content
    ) {}

    public record ContentPart(
            String type,
            String text
    ) {}
}