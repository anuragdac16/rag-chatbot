# RAG Chatbot

A Spring Boot API that lets you upload text documents or PDFs, then ask questions answered using information retrieved from those documents. It uses Retrieval-Augmented Generation (RAG): the application searches your indexed content and gives relevant passages to a language model as context.

## What the application does

1. Accepts a `.txt` upload at `POST /api/ingest` or a `.pdf` upload at `POST /api/ingest-pdf`.
2. Extracts text and splits it into overlapping chunks.
3. Creates an embedding for each chunk and stores the text, vector, and metadata in PostgreSQL with pgvector.
4. Accepts a question at `POST /api/chat`, retrieves up to six similar chunks, and sends the question and retrieved context to Ollama.
5. Returns the generated answer and previews of the retrieved source chunks.

The project also provides `POST /api/chat/stream` to stream generated answer text as it arrives.

## Technology

- Java 17, Spring Boot 3.3.4, Spring AI 1.0.0-M3
- Ollama: `llama3.2` for chat and `nomic-embed-text` for 768-dimensional embeddings
- PostgreSQL 16 with pgvector and an HNSW vector index
- Maven and Docker Compose

## Included sample documents

- `sample-data/sample_rag_knowledge_base.pdf` — the main PDF demo fixture. It covers RAG concepts and includes sample company IT guidance for corporate VPN access, troubleshooting, and account security.
- `sample-data/rag-demo.txt` — an additional text fixture about the Atlas Notes deployment and rollback process.

The sample PDF is suitable for trying questions such as:

- What are the prerequisites for connecting to the corporate VPN?
- Which VPN profile should an employee select?
- What should someone do if the VPN connection fails?
- Can an employee share their password or MFA code with IT support?
- Does this document explain how to install the VPN client?

Answers depend on the document chunks retrieved and the local language model, so exact wording and source previews can vary.

## Run locally

### Prerequisites

Install Java 17, Maven, Docker with Docker Compose, and [Ollama](https://ollama.com/). Download the configured Ollama models once:

```bash
ollama pull llama3.2
ollama pull nomic-embed-text
```

### Start services

From the project root, start PostgreSQL:

```bash
docker compose up -d
```

Make sure Ollama is running. If it is not already running as a desktop service, start it in a separate terminal:

```bash
ollama serve
```

Start the Spring Boot application from the project root:

```bash
mvn spring-boot:run
```

The API listens at `http://localhost:8080`. Spring AI initializes the pgvector schema on startup.

## Try the sample PDF

### Upload and index it

Use multipart form data with a field named `file`:

```bash
curl -X POST http://localhost:8080/api/ingest-pdf \
  -F "file=@sample-data/sample_rag_knowledge_base.pdf"
```

The response contains the number of indexed chunks. The count depends on document extraction and chunking; for example:

```json
{
  "chunksIndexed": 4,
  "message": "Indexed 4 chunks from sample_rag_knowledge_base.pdf"
}
```

This is an illustrative response; the actual count depends on document extraction and chunking.

### Ask a question

```bash
curl -X POST http://localhost:8080/api/chat \
  -H "Content-Type: application/json" \
  -d '{"question":"What are the prerequisites for connecting to the corporate VPN?"}'
```

The actual answer and retrieved snippets depend on Ollama and retrieval results. An illustrative response for the included PDF could look like:

```json
{
  "answer": "Use an approved device that is enrolled in endpoint management, and make sure you have completed multi-factor authentication (MFA) registration before connecting.",
  "sourceChunks": [
    "Employees can access internal company applications from an approved device by connecting to the corporate VPN. Before co..."
  ]
}
```

`sourceChunks` contains previews of retrieved text, not full citations. Preview content and the model's answer can vary from run to run.

Other useful questions for this fixture:

```json
{"question":"Which VPN profile should an employee select?"}
```

```json
{"question":"What should an employee do if the VPN connection fails?"}
```

```json
{"question":"Can an employee share their password or MFA code with IT support?"}
```

```json
{"question":"Does this document explain how to install the VPN client? If not, say that the information is not provided."}
```

The final question exercises the document's stated limitation: it does not provide VPN client installation instructions. The system prompt instructs the model to say when supplied context is insufficient rather than inventing details.

## API reference

### `POST /api/ingest`

Ingest a text file as multipart form data:

```bash
curl -X POST http://localhost:8080/api/ingest \
  -F "file=@sample-data/rag-demo.txt"
```

### `POST /api/ingest-pdf`

Ingest a PDF as multipart form data. The controller accepts filenames ending in `.pdf` (case-insensitive) and returns HTTP 400 for other extensions. This is a filename-extension check, not a guarantee that the uploaded file contents are a valid PDF.

```bash
curl -X POST http://localhost:8080/api/ingest-pdf \
  -F "file=@sample-data/sample_rag_knowledge_base.pdf"
```

Both ingestion endpoints return this response shape:

```json
{
  "chunksIndexed": 4,
  "message": "Indexed 4 chunks from sample_rag_knowledge_base.pdf"
}
```

The chunk count shown here is illustrative and will vary with the uploaded content.

### `POST /api/chat`

Request:

```json
{
  "question": "Which VPN profile should an employee select?"
}
```

Response shape:

```json
{
  "answer": "Select the profile named Corporate Remote Access.",
  "sourceChunks": [
    "Open the company-approved VPN client. Choose the profile named..."
  ]
}
```

The response is generated using the currently indexed documents; the example is illustrative.

### `POST /api/chat/stream`

Accepts the same JSON request as `/api/chat` and streams generated text using Server-Sent Events:

```bash
curl -N -X POST http://localhost:8080/api/chat/stream \
  -H "Content-Type: application/json" \
  -d '{"question":"What troubleshooting steps are recommended if the VPN connection fails?"}'
```

## RAG pipeline and implementation

```text
Text/PDF upload
      -> text extraction
      -> chunking (800-token target, 350-token overlap)
      -> nomic-embed-text embeddings
      -> PostgreSQL/pgvector

Question
      -> embedding and cosine-similarity search
      -> up to 6 retrieved chunks
      -> llama3.2 with retrieved context
      -> answer and source previews
```

Chat retrieval first uses a similarity threshold of `0.35`; if that search returns no chunks, it retries for the best six matches without the threshold. The chat prompt asks the model to answer only from the provided context and identify missing information.

The uploaded files are processed from temporary files; the application stores extracted chunks and their embeddings in the vector store, not a permanent copy of the original upload. PDF pages retain reader metadata, and source metadata is attached to the documents.

## Configuration and local data

Settings are in `src/main/resources/application.yml`. By default the application connects to:

- PostgreSQL: `localhost:5432`, database `ragdb`
- Ollama: `http://localhost:11434`
- API: `http://localhost:8080`

The current PostgreSQL username and password in the local configuration are development defaults; replace them and use managed secrets before deploying beyond local development.

Stop PostgreSQL while preserving indexed data:

```bash
docker compose down
```

Delete the database volume and all indexed data:

```bash
docker compose down -v
```

## Project layout

```text
src/main/java/com/example/ragchatbot/
├── RagChatbotApplication.java
├── controller/RagController.java
├── model/Dtos.java
└── service/
    ├── ChatService.java
    └── IngestionService.java
```

- `RagController` exposes the upload, chat, and streaming API endpoints.
- `IngestionService` extracts text, splits documents, and stores chunks.
- `ChatService` retrieves relevant chunks and calls the chat model.
- `Dtos` defines the request and response data structures.
