package com.example.ragchatbot.service;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;

import java.util.List;
import java.util.stream.Collectors;

@Service
public class ChatService {

    private static final String SYSTEM_TEMPLATE = """
            You are a helpful assistant answering questions using ONLY the context below.
            If the answer isn't in the context, say you don't know — do not make things up.

            Context:
            {context}
            """;

    private final ChatClient chatClient;
    private final VectorStore vectorStore;

    public ChatService(ChatClient.Builder chatClientBuilder, VectorStore vectorStore) {
        this.chatClient = chatClientBuilder.build();
        this.vectorStore = vectorStore;
    }

    public ChatResult answer(String question) {
        // 1. Similarity search — top 4 most relevant chunks
        SearchRequest searchRequest = SearchRequest.query(question)
                .withTopK(4)
                .withSimilarityThreshold(0.6);

        List<Document> relevant = vectorStore.similaritySearch(searchRequest);

        String context = relevant.stream()
                .map(Document::getContent)
                .collect(Collectors.joining("\n\n---\n\n"));

        // 2. Call the LLM with the retrieved context stuffed into the system prompt
        String answer = chatClient.prompt()
                .system(SYSTEM_TEMPLATE.replace("{context}", context))
                .user(question)
                .call()
                .content();

        List<String> sources = relevant.stream()
                .map(doc -> doc.getContent().substring(0, Math.min(120, doc.getContent().length())) + "...")
                .toList();

        return new ChatResult(answer, sources);
    }

    public record ChatResult(String answer, List<String> sourceChunks) {}

    /**
     * Same retrieval + prompt-building as answer(), but streams the model's
     * response token-by-token instead of blocking for the full completion.
     * Retrieval itself still happens synchronously first, since the LLM call
     * needs the context before it can start generating.
     */
    public Flux<String> streamAnswer(String question) {
        SearchRequest searchRequest = SearchRequest.query(question)
                .withTopK(4)
                .withSimilarityThreshold(0.6);

        List<Document> relevant = vectorStore.similaritySearch(searchRequest);

        String context = relevant.stream()
                .map(Document::getContent)
                .collect(Collectors.joining("\n\n---\n\n"));

        return chatClient.prompt()
                .system(SYSTEM_TEMPLATE.replace("{context}", context))
                .user(question)
                .stream()
                .content();
    }
}
