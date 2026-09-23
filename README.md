# RAG Chatbot (Spring Boot + Spring AI + pgvector)

A minimal RAG (Retrieval-Augmented Generation) chatbot: upload text docs,
they get chunked and embedded into Postgres/pgvector, then you ask questions
and get answers grounded in your own content.

## Stack
- Spring Boot 3.3 + Spring AI 1.0.0-M3
- Ollama for local chat generation and `nomic-embed-text` embeddings
- Postgres + pgvector for the vector store

## Run locally

The application uses Docker for PostgreSQL/pgvector, Ollama for the chat and
embedding models, and Maven to run the Spring Boot application.

### Prerequisites

Install these tools once:

- Java 17
- Docker Desktop with Docker Compose
- Maven
- Ollama

On macOS, install them with Homebrew:

```bash
brew install openjdk@17 maven ollama
```

Start Docker Desktop before running the commands below. Verify the tools:

```bash
java -version
mvn -version
docker --version
docker compose version
ollama --version
```

### One-time Ollama setup

Download the models required by the application:

```bash
ollama pull llama3.2
ollama pull nomic-embed-text
```

### Start the application

First, open a terminal and move to the project root. Run this command before
any project command so Docker Compose can find `docker-compose.yml`:

```bash
cd /Users/anuraggupta/Documents/ragchatbot
```

Use three terminal windows and leave the required processes running.

**Terminal 1 - start Postgres with pgvector:**

```bash
cd /Users/anuraggupta/Documents/ragchatbot
docker compose up -d
docker compose ps
```

The `postgres` service should show as running and is available at
`localhost:5432`. If the terminal says `no configuration file provided`, run
`cd /Users/anuraggupta/Documents/ragchatbot` first. Alternatively, specify the
file explicitly:

```bash
docker compose -f /Users/anuraggupta/Documents/ragchatbot/docker-compose.yml up -d
```

**Terminal 2 - start Ollama:**

```bash
ollama serve
```

If Ollama is already running through the Ollama desktop app, skip this step.
The application expects Ollama at `http://localhost:11434`.

**Terminal 3 - start the Spring Boot server:**

```bash
cd /Users/anuraggupta/Documents/ragchatbot
mvn spring-boot:run
```

The API is ready when the logs show that Spring Boot has started. It listens on
`http://localhost:8080`. The first startup creates the pgvector schema
automatically.

### Verify the application

In a fourth terminal, run these commands from the project root:

```bash
cd /Users/anuraggupta/Documents/ragchatbot
curl -F "file=@sample-data/rag-demo.txt" http://localhost:8080/api/ingest

curl -X POST http://localhost:8080/api/chat \
  -H "Content-Type: application/json" \
  -d '{"question":"What does the deployment process look like?"}'
```

The ingest request should report the number of indexed chunks. The chat request
should return an answer with source chunks.

### Daily startup

After the one-time setup, repeat this sequence:

**Terminal 1:**

```bash
cd /Users/anuraggupta/Documents/ragchatbot
docker compose up -d
```

**Terminal 2:**

```bash
ollama serve
```

**Terminal 3:**

```bash
cd /Users/anuraggupta/Documents/ragchatbot
mvn spring-boot:run
```

Run the `ollama pull` commands again only when adding or changing models.

### Stop the application

- Stop Spring Boot and `ollama serve` with `Ctrl+C` in their terminals.
- Stop Postgres when it is no longer needed:

  ```bash
  cd /Users/anuraggupta/Documents/ragchatbot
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
- `ChatService` retrieves up to 6 chunks with a 0.35 similarity threshold. If no
  chunks pass that threshold, it retries with the best 6 matches so short or
  differently worded questions still receive useful context.
