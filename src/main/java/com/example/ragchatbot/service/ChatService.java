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

    private static final int TOP_K = 6;
    private static final double SIMILARITY_THRESHOLD = 0.35;

    private static final String SYSTEM_TEMPLATE = """
            You are a helpful assistant answering questions using ONLY the context below.
            Use the context to answer the question directly and explain the answer
            clearly. If the context does not contain enough information, say what
            is missing instead of inventing specific details.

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
        List<Document> relevant = retrieveRelevantDocuments(question);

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
        List<Document> relevant = retrieveRelevantDocuments(question);

        String context = relevant.stream()
                .map(Document::getContent)
                .collect(Collectors.joining("\n\n---\n\n"));

        return chatClient.prompt()
                .system(SYSTEM_TEMPLATE.replace("{context}", context))
                .user(question)
                .stream()
                .content();
    }

    private List<Document> retrieveRelevantDocuments(String question) {
        SearchRequest searchRequest = SearchRequest.query(question)
                .withTopK(TOP_K)
                .withSimilarityThreshold(SIMILARITY_THRESHOLD);

        List<Document> relevant = vectorStore.similaritySearch(searchRequest);

        // A strict threshold can hide useful chunks for short or differently
        // worded questions. Retry without the threshold rather than sending an
        // empty context to the model.
        if (relevant.isEmpty()) {
            relevant = vectorStore.similaritySearch(
                    SearchRequest.query(question).withTopK(TOP_K));
        }

        return relevant;
    }
}
