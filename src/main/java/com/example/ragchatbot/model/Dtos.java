package com.example.ragchatbot.model;

import java.util.List;

public class Dtos {

    /** conversationId is optional: when missing, the server starts a new conversation and returns its id. */
    public record ChatRequest(String question, String conversationId) { }

    public record ChatResponse(String answer, List<String> sourceChunks, String conversationId) { }

    public record IngestResponse(int chunksIndexed, String message) { }

    /** One line of stored conversation history. role is "user" or "assistant". */
    public record HistoryMessage(String role, String text) { }
}
