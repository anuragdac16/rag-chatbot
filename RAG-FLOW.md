> **Note (v0.2):** this document describes the first version of the project (Spring AI 1.0.0-M3, `llama3.2`,
> top-6 retrieval without a threshold). Since v0.2 the app uses Spring AI 1.1.8, a similarity threshold, persistent
> chat memory and an expert system prompt, and `TokenTextSplitter`'s 350 is a minimum length in characters, not an overlap.
> See [README.md](README.md) and [LEARNING-GUIDE.md](LEARNING-GUIDE.md) for the current behaviour.

# RAG Chatbot Flow

This application uses Retrieval-Augmented Generation (RAG). Documents are
converted into searchable vector chunks, and chat questions retrieve the most
relevant chunks before asking the language model to generate an answer.
The application uses Ollama for both embeddings and chat generation,
PostgreSQL with pgvector for storage, and Spring AI to connect these parts.

The main current demo fixture is `sample-data/sample_rag_knowledge_base.pdf`.
It covers RAG concepts and includes corporate VPN setup, troubleshooting, and
account-security guidance. `sample-data/rag-demo.txt` is an additional fixture
about the Atlas Notes deployment and rollback process.

## Overall flow

```text
Upload document
      |
      v
Read document text
      |
      v
Split text into chunks
      |
      v
Create an embedding for each chunk
      |
      v
Store text, embeddings, and metadata in PostgreSQL/pgvector
      |
      v
User asks a question
      |
      v
Create an embedding for the question
      |
      v
Search for similar document chunks
      |
      v
Send the question and matching chunks to llama3.2
      |
      v
Return the answer and source previews
```

## 1. Ingest API

The text ingestion endpoint is:

```http
POST /api/ingest
Content-Type: multipart/form-data
```

Example:

```bash
curl -F "file=@sample-data/rag-demo.txt" \
  http://localhost:8080/api/ingest
```

### Step 1: Receive the uploaded file

`RagController.ingest()` receives the file as a `MultipartFile` and copies it
to a temporary file:

```java
Path tempFile = Files.createTempFile("ingest-", "-" + file.getOriginalFilename());
file.transferTo(tempFile);
```

The original file is not permanently stored in the project directory.

### Step 2: Read the file

`IngestionService.ingestResource()` uses Spring AI's `TextReader`:

```java
TextReader reader = new TextReader(resource);
List<Document> rawDocs = reader.get();
```

Each Spring AI `Document` contains text and metadata. The source filename is
also recorded as metadata:

```java
reader.getCustomMetadata().put("source", resource.getFilename());
```

### Step 3: Split the document into chunks

The document is divided into smaller pieces using `TokenTextSplitter`:

```java
new TokenTextSplitter(800, 350, 5, 10000, true);
```

The important settings are approximately:

- Maximum chunk size: 800 tokens
- Chunk overlap: 350 tokens
- Minimum chunk size: 5 tokens
- Maximum number of chunks: 10,000

The overlap preserves context between neighboring chunks. The splitter
returns a list of chunks:

```java
List<Document> chunks = splitter.apply(rawDocs);
```

### Step 4: Generate embeddings and store the chunks

This call sends the chunks to the configured vector store:

```java
vectorStore.add(chunks);
```

Spring AI uses Ollama's `nomic-embed-text` model to convert every chunk into a
768-dimensional numerical vector:

```text
"Deployment uses Docker..."
        |
        v
[0.12, -0.44, 0.08, ..., 0.31]
```

PostgreSQL/pgvector stores:

- The original chunk text
- The 768-dimensional embedding vector
- Metadata such as the source filename
- A generated record identifier

The embedding model is configured in `application.yml`:

```yaml
spring:
  ai:
    ollama:
      embedding:
        options:
          model: nomic-embed-text
```

The PostgreSQL connection is:

```yaml
spring:
  datasource:
    url: jdbc:postgresql://localhost:5432/ragdb
    username: postgres
    password: postgres
```

The vector store is configured as:

```yaml
spring:
  ai:
    vectorstore:
      pgvector:
        index-type: HNSW
        distance-type: COSINE_DISTANCE
        dimensions: 768
        initialize-schema: true
```

`initialize-schema: true` allows Spring AI to create the required vector-store
schema automatically.

After ingestion, the temporary file is deleted:

```java
Files.deleteIfExists(tempFile);
```

The response reports the number of chunks indexed:

```json
{
  "chunksIndexed": 4,
  "message": "Indexed 4 chunks from rag-demo.txt"
}
```

This is an illustrative response; the actual count depends on the uploaded file
and chunking.

## 2. Chat API

The chat endpoint is:

```http
POST /api/chat
Content-Type: application/json
```

Example:

```bash
curl -X POST http://localhost:8080/api/chat \
  -H "Content-Type: application/json" \
  -d '{"question":"What are the prerequisites for connecting to the corporate VPN?"}'
```

### Step 1: Receive the question

The request is mapped to:

```java
public record ChatRequest(String question) { }
```

The controller passes the question to:

```java
chatService.answer(request.question());
```

### Step 2: Find relevant chunks

`ChatService` searches the vector store:

```java
SearchRequest searchRequest = SearchRequest.query(question)
        .withTopK(6)
        .withSimilarityThreshold(0.35);

List<Document> relevant = vectorStore.similaritySearch(searchRequest);
```

This means:

- Return at most six matching chunks
- First return chunks whose similarity is at least `0.35`
- Use semantic similarity instead of exact keyword matching

The question is converted into an embedding using the same
`nomic-embed-text` embedding configuration. pgvector compares the question
vector with the stored document vectors using cosine distance.

For example, a question about "deployment" can match content that says
"release process" even when the exact words are different.

### Step 3: Build the context

The matching chunk text is joined together:

```java
String context = relevant.stream()
        .map(Document::getContent)
        .collect(Collectors.joining("\n\n---\n\n"));
```

The resulting context looks like:

```text
Matching chunk 1
---
Matching chunk 2
---
Matching chunk 3
---
Matching chunk 4
---
Matching chunk 5
---
Matching chunk 6
```

### Step 4: Ask the language model

The context is inserted into the system prompt. The current prompt is:

```text
You are a helpful assistant answering questions using ONLY the context below.
Use the context to answer the question directly and explain the answer
clearly. If the context does not contain enough information, say what is
missing instead of inventing specific details.

Context:
[matching document chunks]
```

The question and context are sent to Ollama:

```java
String answer = chatClient.prompt()
        .system(SYSTEM_TEMPLATE.replace("{context}", context))
        .user(question)
        .call()
        .content();
```

The configured chat model is:

```yaml
spring:
  ai:
    ollama:
      chat:
        options:
          model: llama3.2
          temperature: 0.3
```

The model receives:

```text
System instructions + retrieved context
User question
```

It generates an answer using the retrieved context. The system prompt tells
the model to explain what information is missing rather than inventing
specific details when the context is insufficient.

### Step 5: Return the answer and sources

The response includes the generated answer and a short preview of each
retrieved chunk:

```java
List<String> sources = relevant.stream()
        .map(doc -> doc.getContent()
                .substring(0, Math.min(120, doc.getContent().length())) + "...")
        .toList();
```

Example response:

```json
{
  "answer": "Use an approved device enrolled in endpoint management, and complete multi-factor authentication (MFA) registration before connecting.",
  "sourceChunks": [
    "Employees can access internal company applications from an approved device by connecting to the corporate VPN. Before co..."
  ]
}
```

This is an illustrative response based on the included PDF. The actual answer
and retrieved source previews can vary with the retrieval results and Ollama
model output.

The `sourceChunks` values are currently text previews. They are not full
citations and do not currently include chunk IDs, page numbers, or clickable
document links.

## 3. What PostgreSQL stores

The original uploaded file is not permanently stored by this application.
Instead, the searchable content is stored as document chunks and embeddings.

| Stored value | Purpose |
|---|---|
| Chunk text | The original section of the uploaded document |
| Embedding vector | Numerical representation used for similarity search |
| Metadata | Source filename and PDF-related metadata |
| Record identifier | Identifies the vector-store record |

PostgreSQL data persists in the Docker volume:

```yaml
volumes:
  - pgdata:/var/lib/postgresql/data
```

Stopping and restarting the container keeps the ingested documents:

```bash
docker compose down
docker compose up -d
```

To delete the database and all ingested vectors:

```bash
docker compose down -v
```

## 4. PDF ingestion

PDFs use the separate endpoint:

```bash
curl -F "file=@sample-data/sample_rag_knowledge_base.pdf" \
  http://localhost:8080/api/ingest-pdf
```

The multipart form field must be named `file`. The controller accepts a
filename ending in `.pdf` (case-insensitive) and returns HTTP 400 for another
extension. This filename check does not validate the actual PDF contents.

The PDF flow is:

```text
PDF upload
   |
   v
Read the PDF one page at a time
   |
   v
Attach source and page metadata
   |
   v
Split pages into chunks
   |
   v
Generate embeddings
   |
   v
Store text, vectors, and metadata in pgvector
```

`PagePdfDocumentReader` is configured to read one page per initial document:

```java
.withPagesPerDocument(1)
```

The resulting page documents retain reader metadata, including page-related
metadata, and are passed through the same `TokenTextSplitter` and vector-store
process as text files. The source filename is explicitly added to each PDF
document's metadata.

## 5. Why an answer may be incorrect or unavailable

Answer quality depends on:

- The document being ingested before the question is asked
- Both Ollama models being available
- The correct chunks being retrieved
- The similarity threshold being appropriate
- The chunks containing enough context
- The language model following the system instructions

Current retrieval settings:

```java
.withTopK(6)
.withSimilarityThreshold(0.35)
```

If no chunks pass the threshold, the application automatically retries with
the best six matches without a threshold:

```java
if (relevant.isEmpty()) {
    relevant = vectorStore.similaritySearch(
            SearchRequest.query(question).withTopK(TOP_K));
}
```

This fallback prevents short or differently worded questions from producing
an empty context. It does not guarantee that the returned chunks contain the
answer, so the model can still explain that the available context is
insufficient.

If unrelated content is being returned, increase `SIMILARITY_THRESHOLD` in
`ChatService`. If relevant content is still missing, increase `TOP_K` or lower
the threshold slightly.

## 6. Streaming chat API

The application also provides:

```bash
curl -N -X POST http://localhost:8080/api/chat/stream \
  -H "Content-Type: application/json" \
  -d '{"question":"What troubleshooting steps are recommended if the VPN connection fails?"}'
```

The flow is the same as `/api/chat`:

```text
Question
   |
   v
Retrieve relevant chunks
   |
   v
Send context to llama3.2
   |
   v
Return generated tokens as they arrive
```

The difference is that `/api/chat` waits for the complete response, while
`/api/chat/stream` returns the generated content incrementally using
Server-Sent Events.

## Related source files

- `RagController.java`: Defines `/ingest`, `/ingest-pdf`, `/chat`, and
  `/chat/stream`.
- `IngestionService.java`: Reads files, splits text, creates embeddings, and
  writes to the vector store.
- `ChatService.java`: Retrieves similar chunks, builds the prompt, and calls
  the chat model.
- `Dtos.java`: Defines the request and response records.
- `application.yml`: Configures PostgreSQL, pgvector, Ollama, and the models.
