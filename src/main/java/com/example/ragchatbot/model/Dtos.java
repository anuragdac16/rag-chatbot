package com.example.ragchatbot.model;

import java.util.List;

public class Dtos {

    public record ChatRequest(String question) { }


    public record ChatResponse(String answer, List<String> sourceChunks) { }

    public record IngestResponse(int chunksIndexed, String message) { }
}
