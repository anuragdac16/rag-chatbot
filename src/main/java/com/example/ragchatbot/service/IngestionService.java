package com.example.ragchatbot.service;

import org.springframework.ai.document.Document;
import org.springframework.ai.reader.ExtractedTextFormatter;
import org.springframework.ai.reader.TextReader;
import org.springframework.ai.reader.pdf.PagePdfDocumentReader;
import org.springframework.ai.reader.pdf.config.PdfDocumentReaderConfig;
import org.springframework.ai.transformer.splitter.TokenTextSplitter;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Service;

import java.util.List;

@Service
public class IngestionService {

    private final VectorStore vectorStore;
    private final TokenTextSplitter splitter;

    public IngestionService(VectorStore vectorStore) {
        this.vectorStore = vectorStore;
        // ~800 tokens per chunk with ~100 token overlap is a reasonable default
        // for doc/wiki-style content. Tune for your corpus.
        this.splitter = new TokenTextSplitter(800, 350, 5, 10000, true);
    }

    /**
     * Reads a single text resource, splits it into chunks, embeds each chunk,
     * and writes the embeddings + text into pgvector.
     */
    public int ingestResource(Resource resource) {
        TextReader reader = new TextReader(resource);
        reader.getCustomMetadata().put("source", resource.getFilename());

        List<Document> rawDocs = reader.get();
        List<Document> chunks = splitter.apply(rawDocs);

        vectorStore.add(chunks);
        return chunks.size();
    }

    /**
     * Reads a PDF page-by-page (so each Document keeps its source page number
     * in metadata), splits into chunks, embeds, and stores them.
     */
    public int ingestPdf(Resource resource) {
        PdfDocumentReaderConfig config = PdfDocumentReaderConfig.builder()
                .withPageTopMargin(0)
                .withPageExtractedTextFormatter(ExtractedTextFormatter.builder()
                        .withNumberOfTopTextLinesToDelete(0)
                        .build())
                .withPagesPerDocument(1)
                .build();

        PagePdfDocumentReader reader = new PagePdfDocumentReader(resource, config);

        List<Document> rawDocs = reader.get();
        rawDocs.forEach(doc -> doc.getMetadata().put("source", resource.getFilename()));

        List<Document> chunks = splitter.apply(rawDocs);
        vectorStore.add(chunks);
        return chunks.size();
    }
}
