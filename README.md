# Tech Mentor (RAG chatbot)

A local, private chatbot that acts as a senior mentor for **Java, Spring, SQL / RDBMS and the
surrounding tools** (Git, Docker, Maven, testing...). It runs entirely on your machine with Ollama.

It combines three ingredients on every question:

| Ingredient | What it does | Where |
|---|---|---|
| **Expert persona** | A detailed system prompt: how to teach, what to cover, honesty rules | `src/main/resources/prompts/tech-mentor-system.txt` |
| **RAG** | Your own notes, PDFs and team standards are chunked, embedded and searched; relevant chunks are added to the prompt | `IngestionService`, `ChatService.retrieve` |
| **Conversation memory** | The last 20 messages are stored in PostgreSQL and sent to the model, so follow-ups work and survive restarts | `MemoryConfig`, `MessageChatMemoryAdvisor` |

The model's own knowledge stays the main source for general questions ("how does HashMap work?").
Your documents are used when they are relevant (for example "what are our database naming conventions?").

## What changed from the previous version

- **Upgraded** Spring AI `1.0.0-M3` to `1.1.8` and Spring Boot `3.3.4` to `3.5.15` (Java stays at 17).
  The milestone API was different, so `ChatService` and `IngestionService` were adapted.
- **Better model**: `qwen2.5-coder:7b` (code-focused) instead of `llama3.2`. Switch with `OLLAMA_CHAT_MODEL`.
- **Context window** set to 8192 tokens (`num-ctx`), otherwise Ollama's small default silently cuts the prompt.
- **Expert system prompt** loaded from a file, with the retrieved context passed as a template parameter
  (so code containing `{ }` can never break the prompt).
- **Persistent memory** in PostgreSQL (`spring-ai-starter-model-chat-memory-repository-jdbc`) plus
  `GET/DELETE /api/history`.
- **RAG tuned for a mentor**: top 4 chunks above a similarity threshold, no "nearest 6 regardless of score"
  fallback, and short follow-up questions are enriched with the previous question before searching.
- **Chat UI** at `/` with streaming answers, code blocks, source list, document upload and "New chat".
- **Sample knowledge base** `sample-data/team-engineering-standards.md` (company conventions no public model knows).
- **Bug fix**: uploaded files used to be stored with a temporary file name as their source; the original name is now kept.
- Streaming events are JSON objects, so spaces at the start of a token are not lost.

## Prerequisites

- Java 17+ and Maven 3.9+
- Docker with Docker Compose
- [Ollama](https://ollama.com/) (about 8 GB of free RAM for the 7B model; use `qwen2.5-coder:14b` if you have 16 GB or more)

```bash
ollama pull qwen2.5-coder:7b
ollama pull nomic-embed-text
```

## Run

```bash
docker compose up -d          # PostgreSQL 16 + pgvector
ollama serve                  # skip if Ollama already runs as a desktop service
mvn spring-boot:run
```

Open <http://localhost:8080>.

Tables are created automatically on first start (the vector store and `SPRING_AI_CHAT_MEMORY`).
If you ran the older version, its vector table is compatible (same 768 dimensions and cosine distance).

## Try it

1. Ask a general question: **"Explain how HashMap works internally"**.
2. Ask a follow-up using memory: **"and what changes in Java 8?"**. Restart the app and reload the page: the conversation is still there.
3. Click **Add document** and upload `sample-data/team-engineering-standards.md`.
4. Ask **"What are our database naming conventions?"**. The answer should quote your file and list it under *Knowledge base sources used*.
5. Ask **"Review this: `select * from sales_order where customer_id = 5`, which index would you add?"** and compare with the standards.

## API

```bash
# add knowledge (text, markdown, code, SQL ...) or a PDF
curl -F "file=@sample-data/team-engineering-standards.md" http://localhost:8080/api/ingest
curl -F "file=@sample-data/sample_rag_knowledge_base.pdf"  http://localhost:8080/api/ingest-pdf

# ask (reuse conversationId to continue; omit it to start a new conversation)
curl -X POST http://localhost:8080/api/chat -H "Content-Type: application/json" \
  -d '{"question":"Explain the N+1 problem in JPA","conversationId":"demo"}'

# streaming (Server-Sent Events with JSON payloads)
curl -N -X POST http://localhost:8080/api/chat/stream -H "Content-Type: application/json" \
  -d '{"question":"When should I add an index?","conversationId":"demo"}'

# history
curl "http://localhost:8080/api/history?conversationId=demo"
curl -X DELETE "http://localhost:8080/api/history?conversationId=demo"
```

`conversationId` can be at most 36 characters (the database column size; a UUID fits exactly).

## Configuration (`src/main/resources/application.yml`)

| Setting | Meaning |
|---|---|
| `OLLAMA_CHAT_MODEL` | chat model, default `qwen2.5-coder:7b` |
| `spring.ai.ollama.chat.options.num-ctx` | context window in tokens (raise it if you retrieve more chunks) |
| `app.rag.top-k` | chunks retrieved per question (4) |
| `app.rag.similarity-threshold` | minimum similarity score (0.35). Watch the `RAG: score=...` DEBUG logs and adjust |
| `app.memory.max-messages` | messages of history sent to the model (20) |

## Limits to know about

- A 7B local model is good for learning and everyday questions, but it will make mistakes on deep or
  very recent topics. Always verify important answers against official documentation.
- The chatbot cannot run code; the prompt tells it not to pretend it did.
- Re-uploading the same file adds its chunks again (duplicates). Delete rows from the `vector_store`
  table first if you want to replace a document.
- There is no authentication; keep it on localhost.

See [LEARNING-GUIDE.md](LEARNING-GUIDE.md) for how each part works and exercises to extend it.
