# Learning guide: how Tech Mentor works

Read the code in this order. Each section says what to look at and what to experiment with.

## 1. The life of one question

```
browser ──POST /api/chat/stream──> RagController
                                      │
                                      ▼
                                 ChatService.streamAnswer
   1. retrieve():  question ─embed─> vector ─similarity search in pgvector─> top chunks (score ≥ threshold)
   2. prompt = system prompt (persona + {context} = chunks)
             + memory advisor adds the last 20 messages from PostgreSQL
             + the new user question
   3. Ollama generates tokens ──> streamed back as SSE
   4. memory advisor saves the question and the full answer
```

Turn on `logging.level.org.springframework.ai=DEBUG` (or add a `SimpleLoggerAdvisor`) to see the exact prompt sent to the model.
Seeing the real prompt is the fastest way to understand RAG.

## 2. Embeddings and similarity (`IngestionService`, `ChatService.retrieve`)

- An **embedding model** (`nomic-embed-text`) turns text into 768 numbers. Texts with similar meaning get nearby vectors.
- **pgvector** stores the vectors; an **HNSW index** finds nearest neighbours quickly; **cosine distance** measures closeness.
- `similarityThreshold` drops weak matches. Without it, a general question like "what is a HashMap?" would pull in
  unrelated chunks that distract the model.

Experiments:
1. Set `app.rag.similarity-threshold` to `0.0`, ask a general question, and read the `RAG: score=` logs. Then raise it until
   unrelated chunks disappear. This is how you tune a real system.
2. Ask the same question in different words. Does the same chunk come back?

## 3. Chunking (`TokenTextSplitter`)

`new TokenTextSplitter(800, 350, 5, 10000, true)` means:

| Argument | Meaning |
|---|---|
| 800 | target chunk size in **tokens** |
| 350 | minimum chunk size in **characters**: a chunk is cut at a sentence end only if that end is beyond 350 characters |
| 5 | chunks shorter than 5 characters are not embedded |
| 10000 | maximum chunks per document |
| true | keep line breaks |

Note: `TokenTextSplitter` does **not** overlap chunks (the previous docs described 350 as an overlap; reading the
splitter's source code shows it is a minimum length). If you want overlap, write a small splitter or pre-process the text.

Experiment: change 800 to 200, re-ingest, and watch how answers about long sections change. Small chunks are precise but lose context;
large chunks keep context but dilute the match.

## 4. Prompt engineering (`tech-mentor-system.txt`)

The system prompt is the "personality + rules". Study its parts: expertise list, answer structure, honesty rules,
how to use history, how to use reference material. Then break it on purpose:
- Remove the honesty rules and ask about a method that does not exist (for example `List.reverseAll()`). Does the model invent it?
- Remove the "ignore irrelevant material silently" rule and ask a general question. Does it complain about the knowledge base?

Why the context is a template parameter: `system(s -> s.text(resource).param("context", ...))`. Spring AI renders the system text as a template
in which `{name}` is a placeholder. If you pasted retrieved code (with `{ }`) into the template text itself, rendering would fail.

## 5. Memory (`MemoryConfig`, `MessageChatMemoryAdvisor`)

- LLMs are **stateless**. "Memory" means re-sending previous messages with every request.
- `MessageWindowChatMemory` keeps the last N messages (a sliding window) so the prompt does not grow forever.
- `JdbcChatMemoryRepository` (auto-configured) stores them in the `SPRING_AI_CHAT_MEMORY` table. Inspect it:
  `docker exec -it rag-postgres psql -U postgres ragdb -c "select conversation_id, type, left(content, 60) from spring_ai_chat_memory order by \"timestamp\""`
- The conversation id passed via `ChatMemory.CONVERSATION_ID` selects whose history is loaded. Two ids = two separate conversations.

Experiment: set `app.memory.max-messages: 2` and see the bot forget earlier details.

## 6. Making follow-ups work with RAG (`buildRetrievalQuery`)

Memory fixes the *prompt*, but retrieval searches with the raw question. "and what about indexes?" embeds to nothing useful.
The current fix is simple: for short questions, prepend the previous user question to the search text.

Exercise (a good next step): replace it with **query rewriting**. Make an extra, small LLM call such as
"Rewrite the last question as a standalone question using this history", then search with the rewritten text.
Spring AI has a `RewriteQueryTransformer` and a `RetrievalAugmentationAdvisor` for exactly this; compare their code with ours.

## 7. Streaming (`/api/chat/stream`)

`chatClient.prompt()...stream().content()` returns a `Flux<String>` of tokens. The controller wraps each token in JSON
and sends it as Server-Sent Events. The page reads the response body incrementally and re-renders the growing answer.
JSON is used because SSE removes the leading space of a data line, which would glue words together.

## 8. Model choice and hardware

| Model | Download | Good for |
|---|---|---|
| `qwen2.5-coder:7b` (default) | about 5 GB | Java, SQL, shell; needs roughly 8 GB RAM |
| `qwen2.5-coder:14b` | about 9 GB | clearly better reasoning; roughly 16 GB RAM |
| `llama3.2` (3B) | about 2 GB | very fast, but noticeably weaker at code |

Run `ollama list` to see what you have, then `OLLAMA_CHAT_MODEL=<name> mvn spring-boot:run`. Ask the same 5 questions to two models and compare.
If answers are cut off or ignore your documents, increase `num-ctx` (it uses more RAM).

## 9. Exercises to extend the project

1. **Evaluate it**: write 10 questions with expected facts (half general, half about your documents) and a script that calls `/api/chat` and checks them. Re-run after every change to prompt, chunk size or model.
2. **Metadata filters**: tag chunks with a `topic` (java, sql, standards) at ingestion and filter retrieval with `SearchRequest.filterExpression`.
3. **Duplicate-safe ingestion**: store a hash of each file; skip or replace a file that was already indexed.
4. **Tools**: add a `@Tool` that executes a read-only SQL query against a sample database and let the mentor explain the result (this is where the earlier agentic examples connect).
5. **Hybrid search**: combine vector search with PostgreSQL full-text search for exact identifiers (class names, error codes), where embeddings are weak.
6. **Tests**: use Testcontainers (`pgvector/pgvector:pg16`) and a mocked `ChatModel` to test retrieval and history without a real LLM.
