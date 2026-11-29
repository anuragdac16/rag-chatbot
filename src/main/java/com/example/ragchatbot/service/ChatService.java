package com.example.ragchatbot.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.MessageChatMemoryAdvisor;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.MessageType;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;

import java.util.List;
import java.util.stream.Collectors;

/**
 * The "Tech Mentor" brain. Every question goes through three ingredients:
 *
 *   1. the persona prompt  (prompts/tech-mentor-system.txt): who the assistant is and how it teaches
 *   2. retrieved context   (RAG): chunks from the user's own documents, if any are relevant
 *   3. conversation memory (persisted in PostgreSQL): the previous messages of this conversation
 *
 * The model's own knowledge stays the main source for general Java / SQL questions; the
 * knowledge base only adds to it.
 */
@Service
public class ChatService {

    private static final Logger log = LoggerFactory.getLogger(ChatService.class);

    private static final String NO_CONTEXT = "(No relevant material was found in the knowledge base for this question.)";

    /** Questions shorter than this are treated as possible follow-ups ("and what about indexes?"). */
    private static final int FOLLOW_UP_MAX_WORDS = 8;

    private final ChatClient chatClient;
    private final ChatMemory chatMemory;
    private final VectorStore vectorStore;
    private final Resource systemPrompt;
    private final int topK;
    private final double similarityThreshold;

    public ChatService(ChatClient.Builder chatClientBuilder,
                       ChatMemory chatMemory,
                       VectorStore vectorStore,
                       @Value("classpath:prompts/tech-mentor-system.txt") Resource systemPrompt,
                       @Value("${app.rag.top-k:4}") int topK,
                       @Value("${app.rag.similarity-threshold:0.35}") double similarityThreshold) {
        // The memory advisor loads the last N messages of the conversation into every prompt,
        // and saves the new user + assistant messages after the model answers.
        this.chatClient = chatClientBuilder
                .defaultAdvisors(MessageChatMemoryAdvisor.builder(chatMemory).build())
                .build();
        this.chatMemory = chatMemory;
        this.vectorStore = vectorStore;
        this.systemPrompt = systemPrompt;
        this.topK = topK;
        this.similarityThreshold = similarityThreshold;
    }

    public record ChatResult(String answer, List<String> sourceChunks) {}

    public record StreamResult(List<String> sourceChunks, Flux<String> tokens) {}

    private record Retrieval(String context, List<String> previews) {}

    public ChatResult answer(String question, String conversationId) {
        Retrieval retrieval = retrieve(question, conversationId);

        String answer = chatClient.prompt()
                // The context is passed as a template PARAMETER, never concatenated into the prompt
                // text: Spring AI renders the system text as a template where { } are special, so
                // code snippets with braces would otherwise break the prompt.
                .system(s -> s.text(systemPrompt).param("context", retrieval.context()))
                .user(question)
                .advisors(a -> a.param(ChatMemory.CONVERSATION_ID, conversationId))
                .call()
                .content();

        return new ChatResult(answer, retrieval.previews());
    }

    /**
     * Same as answer(), but the model's response is streamed token by token.
     * Retrieval still runs first (and synchronously), because the model needs the context
     * before it can start generating.
     */
    public StreamResult streamAnswer(String question, String conversationId) {
        Retrieval retrieval = retrieve(question, conversationId);

        Flux<String> tokens = chatClient.prompt()
                .system(s -> s.text(systemPrompt).param("context", retrieval.context()))
                .user(question)
                .advisors(a -> a.param(ChatMemory.CONVERSATION_ID, conversationId))
                .stream()
                .content();

        return new StreamResult(retrieval.previews(), tokens);
    }

    public List<Message> history(String conversationId) {
        return chatMemory.get(conversationId);
    }

    public void clearHistory(String conversationId) {
        chatMemory.clear(conversationId);
    }

    // ---------------------------------------------------------------- retrieval

    private Retrieval retrieve(String question, String conversationId) {
        String query = buildRetrievalQuery(question, conversationId);

        // Only chunks above the similarity threshold are used. There is deliberately NO fallback
        // to "the 6 nearest chunks whatever their score": for a general question such as
        // "what is a HashMap?" that would stuff unrelated text into the prompt and distract the model.
        List<Document> docs = vectorStore.similaritySearch(SearchRequest.builder()
                .query(query)
                .topK(topK)
                .similarityThreshold(similarityThreshold)
                .build());

        if (docs == null || docs.isEmpty()) {
            log.debug("RAG: no chunk above threshold {} for query '{}'", similarityThreshold, query);
            return new Retrieval(NO_CONTEXT, List.of());
        }

        // Scores in the log are the easiest way to tune app.rag.similarity-threshold.
        docs.forEach(d -> log.debug("RAG: score={} source={}", d.getScore(), label(d)));

        String context = docs.stream()
                .map(d -> "[Source: " + label(d) + "]\n" + d.getText())
                .collect(Collectors.joining("\n\n---\n\n"));

        List<String> previews = docs.stream()
                .map(d -> "[" + label(d) + "] " + preview(d.getText()))
                .toList();

        return new Retrieval(context, previews);
    }

    /**
     * A short follow-up such as "and what about indexes?" has almost no meaning on its own, so its
     * embedding would match nothing useful. For short questions we prepend the previous user
     * question to the search text. (A more powerful version asks the LLM to rewrite the follow-up
     * into a standalone question; see LEARNING-GUIDE.md.)
     */
    private String buildRetrievalQuery(String question, String conversationId) {
        if (question.trim().split("\\s+").length >= FOLLOW_UP_MAX_WORDS) {
            return question;
        }
        List<Message> history = chatMemory.get(conversationId);
        for (int i = history.size() - 1; i >= 0; i--) {
            Message message = history.get(i);
            if (message.getMessageType() == MessageType.USER && message.getText() != null) {
                return message.getText() + "\n" + question;
            }
        }
        return question;
    }

    private static String label(Document doc) {
        Object source = doc.getMetadata().getOrDefault("source", "unknown");
        Object page = doc.getMetadata().get("page_number");
        return page != null ? source + ", page " + page : String.valueOf(source);
    }

    private static String preview(String text) {
        String flat = text == null ? "" : text.replaceAll("\\s+", " ").trim();
        return flat.length() <= 120 ? flat : flat.substring(0, 120) + "...";
    }
}
