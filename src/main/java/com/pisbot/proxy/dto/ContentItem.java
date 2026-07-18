package com.pisbot.proxy.dto;

public record ContentItem(String type, String text) {
    public static ContentItem inputText(String text) {
        return new ContentItem("input_text", text);
    }
}