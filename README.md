# RAG Chatbot (Spring Boot + Spring AI + pgvector)

A minimal RAG (Retrieval-Augmented Generation) chatbot: upload text docs,
they get chunked and embedded into Postgres/pgvector, then you ask questions
and get answers grounded in your own content.

## Stack
- Spring Boot 3.3 + Spring AI 1.0.0-M3
- Ollama for local chat generation and `nomic-embed-text` embeddings
- Postgres + pgvector for the vector store

## Start the server

The application needs three things running locally: Docker (Postgres/pgvector),
Ollama (the chat and embedding models), and the Spring Boot application.

### Prerequisites (one-time setup)

Install the following before starting the project:

- Java 17
- Docker Desktop with Docker Compose
- Maven (`brew install maven` on macOS)
- Ollama (`brew install ollama` on macOS)

On macOS, the installation commands are:

```bash
brew install openjdk@17 maven ollama
```

From the project root, download the models once:

```bash
ollama pull llama3.2
ollama pull nomic-embed-text
```

### Start locally

Use three terminal windows, leaving the first two running while you use the
application.

**Terminal 1 - start Postgres with pgvector:**

```bash
cd /path/to/rag-chatbot
docker compose up -d
docker compose ps
```

The `postgres` service should show as running and is available at
`localhost:5432`.

**Terminal 2 - start Ollama:**

```bash
ollama serve
```

If Ollama is already running (for example, through the Ollama desktop app),
leave this terminal step out. The application expects Ollama at
`http://localhost:11434`.

**Terminal 3 - start the Spring Boot server:**

```bash
cd /path/to/rag-chatbot
mvn spring-boot:run
```

The API is ready when the logs show that Spring Boot has started. It listens on
`http://localhost:8080`. The first startup creates the pgvector schema
automatically.

### Verify the setup

In a fourth terminal, ingest a sample document and ask a question:

```bash
cd /path/to/rag-chatbot
curl -F "file=@sample-data/rag-demo.txt" http://localhost:8080/api/ingest

curl -X POST http://localhost:8080/api/chat \
  -H "Content-Type: application/json" \
  -d '{"question":"What does the deployment process look like?"}'
```

The ingest request should report the number of indexed chunks, and the chat
request should return an answer with source chunks.

### Daily restart

After the one-time setup, the usual startup sequence is:

**Terminal 1:**

```bash
cd /path/to/rag-chatbot
docker compose up -d
```

**Terminal 2:**

```bash
ollama serve
```

**Terminal 3:**

```bash
cd /path/to/rag-chatbot
mvn spring-boot:run
```

Run the `ollama pull` commands again only when changing or adding models.

### Stop the server

- Stop Spring Boot and `ollama serve` with `Ctrl+C` in their terminals.
- Stop Postgres when it is no longer needed:

  ```bash
  docker compose down
  ```

`docker compose down` keeps the database data in the `pgdata` volume. To
delete the local database and all ingested documents as well, use:

```bash
docker compose down -v
```

### Troubleshooting

- **Cannot connect to Postgres:** make sure Docker Desktop is running and
  check `docker compose ps` and `docker compose logs postgres`.
- **Cannot connect to Ollama:** make sure `ollama serve` is running and verify
  with `ollama list`.
- **Model not found:** run `ollama pull llama3.2` and
  `ollama pull nomic-embed-text`.
- **Port already in use:** stop the process using port `5432`, `11434`, or
  `8080`, or change the corresponding application configuration.

## Usage

**Ingest a document:**
```bash
curl -F "file=@your-notes.txt" http://localhost:8080/api/ingest
```

**Ask a question:**
```bash
curl -X POST http://localhost:8080/api/chat \
  -H "Content-Type: application/json" \
  -d '{"question":"What does the deployment process look like?"}'
```

## Project structure
```
src/main/java/com/example/ragchatbot/
├── RagChatbotApplication.java   # entry point
├── controller/RagController.java # REST endpoints: /api/ingest, /api/chat
├── service/
│   ├── IngestionService.java     # chunking + embedding + storage
│   └── ChatService.java          # similarity search + prompt + LLM call
└── model/Dtos.java               # request/response records
```

## Next steps to extend this
- Swap `TextReader` for a `PdfDocumentReader` (Spring AI has one) to ingest PDFs directly
- Add metadata filtering (e.g. filter by source doc) to `SearchRequest`
- Stream responses instead of blocking (`chatClient.prompt()...stream()`)
- Add a simple frontend, or wire this into a Slack/Teams bot
- Use different Ollama chat or embedding models if needed
- Add evaluation: log question/answer/sources and periodically review for hallucination or missed retrieval

## Notes
- `initialize-schema: true` in `application.yml` auto-creates the pgvector table on first run — fine for dev, turn it off and manage schema explicitly for production.
- `nomic-embed-text` produces 768-dimensional embeddings. If you previously used OpenAI embeddings, reset the development database before restarting and re-ingest all documents.
- The similarity threshold (0.6) and topK (4) in `ChatService` are starting points — tune based on your corpus and how strict you want retrieval to be.
