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
        // Constructor arguments (see TokenTextSplitter):
        //   800   = target chunk size in tokens
        //   350   = minimum chunk size in CHARACTERS. A chunk is only cut at a sentence end if
        //           that end is after this many characters. This is NOT an overlap:
        //           TokenTextSplitter does not overlap chunks at all.
        //   5     = chunks shorter than this many characters are not embedded
        //   10000 = maximum number of chunks per document
        //   true  = keep line separators inside the chunks
        this.splitter = new TokenTextSplitter(800, 350, 5, 10000, true, List.of('.', '?', '!', '\n'));
    }

    /**
     * Reads a text-like resource (txt, md, java, sql, ...), splits it into chunks, embeds each
     * chunk, and writes the embeddings + text into pgvector.
     *
     * @param sourceName the ORIGINAL file name. It is stored as metadata and shown to the user
     *                   as the answer's source, so it must not be the temporary upload name.
     */
    public int ingestResource(Resource resource, String sourceName) {
        List<Document> rawDocs = new TextReader(resource).get();
        // TextReader sets "source" to the resource's file name (a temp file for uploads),
        // so we overwrite it AFTER reading.
        rawDocs.forEach(doc -> doc.getMetadata().put("source", sourceName));
        return splitAndStore(rawDocs);
    }

    /**
     * Reads a PDF page-by-page (so each Document keeps its source page number in metadata),
     * splits into chunks, embeds, and stores them.
     */
    public int ingestPdf(Resource resource, String sourceName) {
        PdfDocumentReaderConfig config = PdfDocumentReaderConfig.builder()
                .withPageTopMargin(0)
                .withPageExtractedTextFormatter(ExtractedTextFormatter.builder()
                        .withNumberOfTopTextLinesToDelete(0)
                        .build())
                .withPagesPerDocument(1)
                .build();

        List<Document> rawDocs = new PagePdfDocumentReader(resource, config).get();
        rawDocs.forEach(doc -> doc.getMetadata().put("source", sourceName));
        return splitAndStore(rawDocs);
    }

    private int splitAndStore(List<Document> rawDocs) {
        List<Document> chunks = splitter.apply(rawDocs);
        if (chunks.isEmpty()) {
            return 0;
        }
        vectorStore.add(chunks);   // embeds every chunk with nomic-embed-text, then inserts into pgvector
        return chunks.size();
    }
}
