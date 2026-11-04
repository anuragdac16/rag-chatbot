package com.example.ragchatbot.controller;

import com.example.ragchatbot.model.Dtos.*;
import com.example.ragchatbot.service.ChatService;
import com.example.ragchatbot.service.ChatService.ChatResult;
import com.example.ragchatbot.service.IngestionService;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import reactor.core.publisher.Flux;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;

@RestController
@RequestMapping("/api")
public class RagController {

    private final ChatService chatService;
    private final IngestionService ingestionService;

    public RagController(ChatService chatService, IngestionService ingestionService) {
        this.chatService = chatService;
        this.ingestionService = ingestionService;
    }

    /**
     * Upload a text file (docs, README, wiki export, etc.) to be chunked,
     * embedded, and stored in pgvector.
     *
     * curl -F "file=@notes.txt" http://localhost:8080/api/ingest
     */
    @PostMapping(value = "/ingest", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public IngestResponse ingest(@RequestParam("file") MultipartFile file) throws IOException {
        Path tempFile = Files.createTempFile("ingest-", "-" + file.getOriginalFilename());
        file.transferTo(tempFile);

        Resource resource = new FileSystemResource(tempFile);
        int chunkCount = ingestionService.ingestResource(resource);

        Files.deleteIfExists(tempFile);

        return new IngestResponse(chunkCount, "Indexed " + chunkCount + " chunks from " + file.getOriginalFilename());
    }

    /**
     * Ask a question against everything ingested so far.
     *
     * curl -X POST http://localhost:8080/api/chat -H "Content-Type: application/json" \
     *   -d '{"question":"How does the deployment pipeline work?"}'
     */
    @PostMapping("/chat")
    public ChatResponse chat(@RequestBody ChatRequest request) {
        ChatResult result = chatService.answer(request.question());
        return new ChatResponse(result.answer(), result.sourceChunks());
    }

    /**
     * Upload a PDF to be parsed page-by-page, chunked, embedded, and stored.
     *
     * curl -F "file=@handbook.pdf" http://localhost:8080/api/ingest-pdf
     */
    @PostMapping(value = "/ingest-pdf", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public IngestResponse ingestPdf(@RequestParam("file") MultipartFile file) throws IOException {
        String filename = file.getOriginalFilename();
        if (filename == null || !filename.toLowerCase(Locale.ROOT).endsWith(".pdf")) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Only files with a .pdf extension are accepted"
            );
        }

        Path tempFile = Files.createTempFile("ingest-", "-" + file.getOriginalFilename());
        file.transferTo(tempFile);

        Resource resource = new FileSystemResource(tempFile);
        int chunkCount = ingestionService.ingestPdf(resource);

        Files.deleteIfExists(tempFile);

        return new IngestResponse(chunkCount, "Indexed " + chunkCount + " chunks from " + file.getOriginalFilename());
    }

    /**
     * Same as /chat but streams the answer as it's generated (Server-Sent Events),
     * instead of waiting for the full response.
     *
     * curl -N -X POST http://localhost:8080/api/chat/stream -H "Content-Type: application/json" \
     *   -d '{"question":"How does the deployment pipeline work?"}'
     */
    @PostMapping(value = "/chat/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public Flux<String> chatStream(@RequestBody ChatRequest request) {
        return chatService.streamAnswer(request.question());
    }
}
