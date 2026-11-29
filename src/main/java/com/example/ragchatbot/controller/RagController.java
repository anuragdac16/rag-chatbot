package com.example.ragchatbot.controller;

import com.example.ragchatbot.model.Dtos.ChatRequest;
import com.example.ragchatbot.model.Dtos.ChatResponse;
import com.example.ragchatbot.model.Dtos.HistoryMessage;
import com.example.ragchatbot.model.Dtos.IngestResponse;
import com.example.ragchatbot.service.ChatService;
import com.example.ragchatbot.service.ChatService.ChatResult;
import com.example.ragchatbot.service.ChatService.StreamResult;
import com.example.ragchatbot.service.IngestionService;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.ai.chat.messages.MessageType;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;
import reactor.core.publisher.Flux;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api")
public class RagController {

    private final ChatService chatService;
    private final IngestionService ingestionService;
    private final ObjectMapper objectMapper;

    public RagController(ChatService chatService, IngestionService ingestionService, ObjectMapper objectMapper) {
        this.chatService = chatService;
        this.ingestionService = ingestionService;
        this.objectMapper = objectMapper;
    }

    /**
     * Upload a text-like file (notes, markdown, code, SQL, ...) to be chunked, embedded and stored.
     *
     * curl -F "file=@notes.md" http://localhost:8080/api/ingest
     */
    @PostMapping(value = "/ingest", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public IngestResponse ingest(@RequestParam("file") MultipartFile file) throws IOException {
        return ingestUpload(file, false);
    }

    /**
     * Upload a PDF to be parsed page-by-page, chunked, embedded and stored.
     *
     * curl -F "file=@handbook.pdf" http://localhost:8080/api/ingest-pdf
     */
    @PostMapping(value = "/ingest-pdf", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public IngestResponse ingestPdf(@RequestParam("file") MultipartFile file) throws IOException {
        String filename = file.getOriginalFilename();
        if (filename == null || !filename.toLowerCase(Locale.ROOT).endsWith(".pdf")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Only files with a .pdf extension are accepted");
        }
        return ingestUpload(file, true);
    }

    /**
     * Ask the Tech Mentor a question. Send the same conversationId again to continue a conversation;
     * omit it to start a new one (the response contains the id to reuse).
     *
     * curl -X POST http://localhost:8080/api/chat -H "Content-Type: application/json" \
     *   -d '{"question":"Explain the N+1 problem in JPA","conversationId":"demo"}'
     */
    @PostMapping("/chat")
    public ChatResponse chat(@RequestBody ChatRequest request) {
        String question = requireQuestion(request);
        String conversationId = conversationIdOrNew(request);

        ChatResult result = chatService.answer(question, conversationId);
        return new ChatResponse(result.answer(), result.sourceChunks(), conversationId);
    }

    /**
     * Same as /chat but streams the answer as Server-Sent Events. Every event is a small JSON object:
     *   {"conversationId":"...","sources":[...]}   first event
     *   {"token":"..."}                            one per generated token
     *   {"error":"..."}                            if the model call fails
     *   {"done":true}                              last event
     *
     * JSON is used (instead of raw text) because SSE strips the leading space of a data line,
     * which would glue words together when a token starts with a space.
     *
     * curl -N -X POST http://localhost:8080/api/chat/stream -H "Content-Type: application/json" \
     *   -d '{"question":"Explain database indexes","conversationId":"demo"}'
     */
    @PostMapping(value = "/chat/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public Flux<String> chatStream(@RequestBody ChatRequest request) {
        String question = requireQuestion(request);
        String conversationId = conversationIdOrNew(request);

        StreamResult result = chatService.streamAnswer(question, conversationId);

        Flux<String> head = Flux.just(json(Map.of(
                "conversationId", conversationId,
                "sources", result.sourceChunks())));

        Flux<String> tokens = result.tokens()
                .map(token -> json(Map.of("token", token)))
                .onErrorResume(e -> Flux.just(json(Map.of(
                        "error", "The model call failed: " + e.getClass().getSimpleName() + " " + e.getMessage()))));

        return Flux.concat(head, tokens, Flux.just(json(Map.of("done", true))));
    }

    /** The stored messages of a conversation (within the memory window). */
    @GetMapping("/history")
    public List<HistoryMessage> history(@RequestParam String conversationId) {
        return chatService.history(conversationId).stream()
                .filter(m -> m.getMessageType() == MessageType.USER || m.getMessageType() == MessageType.ASSISTANT)
                .map(m -> new HistoryMessage(
                        m.getMessageType() == MessageType.USER ? "user" : "assistant", m.getText()))
                .toList();
    }

    @DeleteMapping("/history")
    public void clearHistory(@RequestParam String conversationId) {
        chatService.clearHistory(conversationId);
    }

    // ---------------------------------------------------------------- helpers

    private IngestResponse ingestUpload(MultipartFile file, boolean pdf) throws IOException {
        String original = file.getOriginalFilename();
        if (original == null || original.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "The uploaded file has no name");
        }
        // keep only the file name: a client could send a path such as ../../x
        String sourceName = Path.of(original).getFileName().toString();

        Path tempFile = Files.createTempFile("ingest-", "-" + sourceName);
        try {
            file.transferTo(tempFile);
            Resource resource = new FileSystemResource(tempFile);
            int chunkCount = pdf
                    ? ingestionService.ingestPdf(resource, sourceName)
                    : ingestionService.ingestResource(resource, sourceName);
            return new IngestResponse(chunkCount, "Indexed " + chunkCount + " chunks from " + sourceName);
        } finally {
            Files.deleteIfExists(tempFile);
        }
    }

    private static String requireQuestion(ChatRequest request) {
        if (request == null || request.question() == null || request.question().isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "'question' must not be empty");
        }
        return request.question().trim();
    }

    /** The JDBC memory table stores conversation_id as VARCHAR(36), exactly the length of a UUID. */
    private static final int MAX_CONVERSATION_ID_LENGTH = 36;

    private static String conversationIdOrNew(ChatRequest request) {
        String id = request.conversationId();
        if (id == null || id.isBlank()) {
            return UUID.randomUUID().toString();
        }
        id = id.trim();
        if (id.length() > MAX_CONVERSATION_ID_LENGTH) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "'conversationId' must be at most " + MAX_CONVERSATION_ID_LENGTH + " characters (a UUID fits exactly)");
        }
        return id;
    }

    private String json(Map<String, ?> payload) {
        try {
            return objectMapper.writeValueAsString(payload);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }
}
