# Akka RAG POC - Architecture & Flow Documentation

## Table of Contents

- [System Overview](#system-overview)
- [Architecture](#architecture)
- [AI Models (2 Models)](#ai-models-2-models)
- [API Endpoints](#api-endpoints)
- [Document Ingestion Flow](#document-ingestion-flow)
- [Text Chunking Strategy](#text-chunking-strategy)
- [How Embeddings Work](#how-embeddings-work)
- [Query / Ask Flow (RAG Pipeline)](#query--ask-flow-rag-pipeline)
- [Vector Search & Ranking](#vector-search--ranking)
- [Database Schema](#database-schema)
- [Configuration](#configuration)
- [Service Class Reference](#service-class-reference)

---

## System Overview

This application implements a **Retrieval-Augmented Generation (RAG)** pipeline built on the **Akka SDK** framework. RAG enhances LLM responses by first retrieving relevant documents from a knowledge base, then providing them as context to the language model when generating answers.

The system uses **two separate AI models** served locally via **Ollama**:

| Model | Name | Purpose |
|-------|------|---------|
| **Embedding Model** | `nomic-embed-text` | Converts text into 768-dimensional vectors |
| **Chat/LLM Model** | `qwen2.5:0.5b` | Generates natural language answers from context |

### High-Level Flow

```
User ──► Akka HTTP Endpoint ──► RAG Service ──► Ollama Models ──► PostgreSQL/pgvector
          (port 9000)           (orchestrator)   (embed + chat)    (vector store)
```

---

## Architecture

### Layered Architecture

```
┌─────────────────────────────────────────────────────────────────────┐
│  CLIENT LAYER                                                       │
│  ┌─────────────────────────────────┐                                │
│  │  Postman / curl / Browser       │                                │
│  └─────────────────────────────────┘                                │
├─────────────────────────────────────────────────────────────────────┤
│  ENDPOINT LAYER                                                     │
│  ┌─────────────────────────────────┐                                │
│  │  RagEndpoint                    │  @HttpEndpoint("/api")         │
│  │  - GET  /api/status             │  Akka HTTP Endpoint            │
│  │  - POST /api/ingest             │  Port 9000                     │
│  │  - POST /api/ask                │                                │
│  └─────────────────────────────────┘                                │
├─────────────────────────────────────────────────────────────────────┤
│  SERVICE LAYER                                                      │
│  ┌──────────────┐ ┌─────────────────────┐ ┌───────────────────────┐│
│  │ RagService   │ │ DocumentIngestion   │ │ EmbeddingService      ││
│  │ (pipeline    │ │ Service             │ │ (Ollama /api/embed)   ││
│  │  orchestrator│ │ (chunk + ingest)    │ │                       ││
│  └──────────────┘ └─────────────────────┘ └───────────────────────┘│
│  ┌───────────────────────┐                                         │
│  │ VectorStoreService    │  pgvector CRUD operations               │
│  │ (store, search, delete│                                         │
│  └───────────────────────┘                                         │
├─────────────────────────────────────────────────────────────────────┤
│  EXTERNAL / INFRASTRUCTURE LAYER                                    │
│  ┌──────────────────────┐  ┌──────────────────────────────────────┐│
│  │  Ollama Server       │  │  PostgreSQL + pgvector               ││
│  │  localhost:11434     │  │  localhost:5432/ragdb                 ││
│  │  - nomic-embed-text  │  │  - document_chunks table             ││
│  │  - qwen2.5:0.5b     │  │  - HNSW index                        ││
│  └──────────────────────┘  └──────────────────────────────────────┘│
└─────────────────────────────────────────────────────────────────────┘
```

### Dependency Wiring

At startup, `RagServiceSetup` (annotated with `@Setup`) reads configuration from `application.conf` and constructs all service instances:

```
application.conf ──► RagServiceSetup ──► DependencyProvider ──► RagEndpoint
                        (@Setup)          (service registry)     (injected)
```

**Dependency graph:**

```
RagServiceSetup
  ├── EmbeddingService(ollamaBaseUrl, embeddingModel)
  ├── VectorStoreService(jdbcUrl, dbUser, dbPassword, dimension)
  ├── DocumentIngestionService(embeddingService, vectorStore)
  └── RagService(embeddingService, vectorStore, ollamaBaseUrl, chatModel)
```

---

## AI Models (2 Models)

The system uses **two separate AI models**, both served locally by Ollama on port 11434.

### Model 1: Embedding Model — `nomic-embed-text`

| Property | Value |
|----------|-------|
| **Name** | `nomic-embed-text` |
| **Parameters** | 137 Million |
| **Architecture** | nomic-bert (GGUF F16) |
| **Output** | 768-dimensional float vector |
| **Size on Disk** | 274 MB |
| **Ollama API** | `POST /api/embed` |
| **Purpose** | Converts text into numerical vector representations for semantic similarity search |
| **Used In** | Ingestion (all chunks) AND Query (user question) |

**API interaction:**

```json
// Request
POST http://localhost:11434/api/embed
{
  "model": "nomic-embed-text",
  "input": "Event sourcing stores all changes as events..."
}

// Response
{
  "embeddings": [
    [0.023, -0.118, 0.445, ...]  // 768 floats
  ]
}
```

### Model 2: Chat/LLM Model — `qwen2.5:0.5b`

| Property | Value |
|----------|-------|
| **Name** | `qwen2.5:0.5b` |
| **Parameters** | 500 Million (0.5B) |
| **Architecture** | Qwen2 (GGUF Q4_K_M) |
| **Output** | Natural language text |
| **Size on Disk** | 397 MB |
| **Ollama API** | `POST /api/chat` |
| **Purpose** | Reads retrieved document context and generates a coherent answer |
| **Used In** | Query only (final answer generation) |

**API interaction:**

```json
// Request
POST http://localhost:11434/api/chat
{
  "model": "qwen2.5:0.5b",
  "stream": false,
  "options": {
    "temperature": 0.2,
    "num_predict": 150,
    "num_ctx": 1024
  },
  "messages": [
    { "role": "system", "content": "You are a helpful assistant..." },
    { "role": "user", "content": "--- CONTEXT ---\n...\nQuestion: ..." }
  ]
}

// Response
{
  "message": {
    "role": "assistant",
    "content": "Event sourcing is a data persistence technique..."
  }
}
```

### When Each Model Is Called

```
POST /api/ingest  ──► nomic-embed-text ONLY (embed each chunk)

POST /api/ask     ──► nomic-embed-text (embed question)
                  ──► pgvector search (find matching chunks)
                  ──► qwen2.5:0.5b (generate answer from context)
```

> **Critical Rule:** The same embedding model must be used for both ingestion and querying. If you embed documents with `nomic-embed-text`, you must also embed queries with `nomic-embed-text`. Different models produce incompatible vector spaces.

---

## API Endpoints

All endpoints are served at `http://localhost:9000` by the Akka runtime. Defined in `RagEndpoint.java`.

### GET /api/status

Health check and chunk count.

```bash
# Request
curl http://localhost:9000/api/status

# Response
{ "status": "ok", "totalChunks": 61 }
```

### POST /api/ingest

Ingests documents from classpath (`src/main/resources/md-docs/`) into the vector database.

```bash
# Request
curl -X POST http://localhost:9000/api/ingest

# Response
{
  "documentsProcessed": 4,
  "chunksCreated": 61,
  "message": "Successfully ingested 4 documents into 61 chunks"
}
```

### POST /api/ask

Executes the full RAG pipeline: embed → search → generate.

```bash
# Request
curl -X POST http://localhost:9000/api/ask \
  -H "Content-Type: application/json" \
  -d '{ "question": "What is event sourcing?" }'

# Response
{
  "answer": "Event sourcing is a data persistence technique...",
  "sources": [
    { "documentName": "event-sourcing.md", "relevanceScore": 0.738 },
    { "documentName": "event-sourcing.md", "relevanceScore": 0.710 }
  ]
}
```

---

## Document Ingestion Flow

### Source Documents

4 markdown files in `src/main/resources/md-docs/` (listed in `manifest.txt`):

| File | Size | Chunks |
|------|------|--------|
| `akka-overview.md` | 3,245 chars | 13 |
| `microservices-patterns.md` | 4,092 chars | 16 |
| `event-sourcing.md` | ~3,500 chars | 14 |
| `cloud-deployment.md` | ~4,500 chars | 18 |
| **Total** | **~15,337 chars** | **61 chunks** |

### Ingestion Pipeline Steps

```
POST /api/ingest
      │
      ▼
┌─────────────────────────────────────────────────┐
│ Step 1: Load Documents from Classpath            │
│ Read manifest.txt → load each .md file           │
└─────────────────────┬───────────────────────────┘
                      ▼
┌─────────────────────────────────────────────────┐
│ Step 2: Delete Existing Chunks                   │
│ DELETE FROM document_chunks WHERE document_name=? │
│ (Enables idempotent re-ingestion)                │
└─────────────────────┬───────────────────────────┘
                      ▼
┌─────────────────────────────────────────────────┐
│ Step 3: Chunk Text                               │
│ Split into 500-char chunks with 100-char overlap │
│ Smart breaks at paragraph/sentence boundaries    │
└─────────────────────┬───────────────────────────┘
                      ▼
┌─────────────────────────────────────────────────┐
│ Step 4: Generate Embeddings (nomic-embed-text)   │
│ For each chunk:                                  │
│   POST /api/embed → 768-dimensional float[]      │
└─────────────────────┬───────────────────────────┘
                      ▼
┌─────────────────────────────────────────────────┐
│ Step 5: Batch Insert into PostgreSQL             │
│ INSERT (document_name, content, chunk_index,     │
│         embedding) for all chunks in transaction │
└─────────────────────┬───────────────────────────┘
                      ▼
┌─────────────────────────────────────────────────┐
│ Step 6: Return IngestResponse                    │
│ { documentsProcessed: 4, chunksCreated: 61 }    │
└─────────────────────────────────────────────────┘
```

---

## Text Chunking Strategy

### Why Chunk?

LLMs have context limits and embedding models work better with focused text. Chunking splits large documents into smaller, semantically meaningful pieces while maintaining overlap so that information at boundaries isn't lost.

### Parameters

| Parameter | Value | Description |
|-----------|-------|-------------|
| **Chunk Size** | 500 characters | Maximum length of each chunk |
| **Chunk Overlap** | 100 characters | Characters shared between adjacent chunks |

### Overlapping Chunks Visualization

```
Document: "AAAAAAAAAABBBBBBBBBBCCCCCCCCCCDDDDDDDDDD..."

Chunk 1:  [AAAAAAAAA|BBBB]
                    ↕ 100 char overlap
Chunk 2:       [BBBB|BBBBBCCCCC]
                         ↕ 100 char overlap
Chunk 3:            [CCCCC|CCCCDDDDDD]
```

Each chunk shares 100 characters with its neighbor, ensuring sentences that span boundaries appear in at least one complete chunk.

### Smart Break Point Selection

The chunker avoids cutting mid-sentence. Priority order:

1. **Paragraph break** (`\n\n`) — highest priority, preserves paragraph structure
2. **Sentence end** (`. ! ?`) — preserves complete sentences
3. **Line break** (`\n`) — preserves line-level structure
4. **Space** (` `) — avoids breaking mid-word
5. **Hard cut** — fallback at exactly chunk size

The break point search only looks within the second half of the chunk (from `chunkSize/2` to `chunkSize`) to ensure each chunk has a minimum viable length.

---

## How Embeddings Work

### What is an Embedding?

An embedding is a numerical representation of text as a **768-dimensional float vector** (array of 768 decimal numbers). Semantically similar texts produce vectors that are close together in high-dimensional space, enabling mathematical similarity comparison.

### Embedding Process

```
"What is event sourcing?"
         │
         ▼
┌─────────────────────┐
│  EmbeddingService   │
│  POST /api/embed    │
│  to Ollama          │
└─────────┬───────────┘
          ▼
┌─────────────────────┐
│  nomic-embed-text   │
│  (137M parameters)  │
│  Transformer model  │
└─────────┬───────────┘
          ▼
[0.023, -0.118, 0.445, 0.891, -0.234, ...]  ← 768 float values
```

### How the EmbeddingService Works

1. Takes raw text string as input
2. Sends HTTP POST to Ollama at `{baseUrl}/api/embed` with the model name and text
3. Ollama runs the text through the `nomic-embed-text` transformer model
4. Returns a JSON response containing a 768-element float array
5. The service parses the response and returns `float[]`

For batch operations (ingestion), chunks are embedded one at a time sequentially to avoid overloading the local Ollama instance.

---

## Query / Ask Flow (RAG Pipeline)

When a user asks a question, the system executes a **5-step RAG pipeline**.

### Pipeline Flow

```
POST /api/ask { "question": "What is event sourcing?" }
      │
      ▼
┌──────────────────────────────────────────────────────────────┐
│ Step 1: EMBED QUESTION                                       │
│ EmbeddingService.embed("What is event sourcing?")            │
│ → nomic-embed-text → [0.023, -0.118, ...] (768-dim)         │
└────────────────────────────┬─────────────────────────────────┘
                             ▼
┌──────────────────────────────────────────────────────────────┐
│ Step 2: VECTOR SIMILARITY SEARCH                             │
│ VectorStoreService.search(queryEmbedding, TOP_K=2, MIN=0.3) │
│ SQL: SELECT ... 1-(embedding <=> ?) AS similarity            │
│      WHERE similarity >= 0.3 ORDER BY distance LIMIT 2       │
│ → Returns top 2 most similar chunks from 61 stored           │
└────────────────────────────┬─────────────────────────────────┘
                             ▼
┌──────────────────────────────────────────────────────────────┐
│ Step 3: BUILD CONTEXT PROMPT                                 │
│ Assemble: system instruction + retrieved chunks + question   │
│                                                              │
│  System: "You are a helpful assistant that answers based     │
│           on provided context..."                            │
│                                                              │
│  User:   "--- CONTEXT ---                                    │
│           [Source: event-sourcing.md | Relevance: 0.74]      │
│           Event sourcing is a technique where...             │
│                                                              │
│           [Source: event-sourcing.md | Relevance: 0.71]      │
│           The Akka SDK uses event sourcing with...           │
│           --- END CONTEXT ---                                │
│                                                              │
│           Question: What is event sourcing?"                 │
└────────────────────────────┬─────────────────────────────────┘
                             ▼
┌──────────────────────────────────────────────────────────────┐
│ Step 4: GENERATE ANSWER (qwen2.5:0.5b)                       │
│ POST /api/chat to Ollama with messages array                 │
│ Model reads context + question → generates grounded answer   │
│ Options: temperature=0.2, num_predict=150, num_ctx=1024      │
└────────────────────────────┬─────────────────────────────────┘
                             ▼
┌──────────────────────────────────────────────────────────────┐
│ Step 5: RETURN RESPONSE                                      │
│ {                                                            │
│   "answer": "Event sourcing is a data persistence...",       │
│   "sources": [                                               │
│     { "documentName": "event-sourcing.md",                   │
│       "relevanceScore": 0.738 },                             │
│     { "documentName": "event-sourcing.md",                   │
│       "relevanceScore": 0.710 }                              │
│   ]                                                          │
│ }                                                            │
└──────────────────────────────────────────────────────────────┘
```

### How the Chat Model Uses Documents to Answer

The chat model (`qwen2.5:0.5b`) receives a structured prompt with **two messages**:

1. **System message** — instructs the model to:
   - Only use information from the provided context
   - If context doesn't contain relevant information, say so
   - Be concise and accurate

2. **User message** — contains:
   - The retrieved document chunks with source attribution and relevance scores
   - The user's original question

The model processes this prompt and generates a response that synthesizes information from the provided context chunks to answer the question. It does NOT have access to any other knowledge — it can only use what's in the context. This is what makes RAG "grounded" and reduces hallucination.

---

## Vector Search & Ranking

### How Cosine Similarity Works

Cosine similarity measures the angle between two vectors in 768-dimensional space:

| Score | Meaning |
|-------|---------|
| **1.0** | Identical direction (identical semantic meaning) |
| **0.7+** | Very similar (highly relevant) |
| **0.5-0.7** | Related (moderately relevant) |
| **0.3-0.5** | Loosely related |
| **< 0.3** | Filtered out (below MIN_SIMILARITY threshold) |
| **0.0** | Orthogonal (completely unrelated) |

### The Search SQL Query

```sql
SELECT document_name, content,
       1 - (embedding <=> ?) AS similarity     -- cosine similarity
FROM document_chunks
WHERE 1 - (embedding <=> ?) >= 0.3             -- minimum threshold
ORDER BY embedding <=> ?                        -- ascending distance = best first
LIMIT 2                                         -- TOP_K
```

The `<=>` operator computes cosine distance. The HNSW index enables approximate nearest neighbor search in milliseconds.

### Ranking & Selection Process

From **61 stored chunks**, the search:

1. Computes cosine similarity between the query vector and every chunk vector (using HNSW index for speed)
2. Filters out chunks below 0.3 similarity (`MIN_SIMILARITY`)
3. Orders remaining chunks by similarity descending
4. Returns the top 2 (`TOP_K`)

**Example result for "What is event sourcing?":**

```
Rank  Document                 Chunk  Similarity  Selected?
───────────────────────────────────────────────────────────
#1    event-sourcing.md        3      0.738       ✅ YES
#2    event-sourcing.md        1      0.710       ✅ YES
#3    event-sourcing.md        5      0.640       ❌ (TOP_K=2)
#4    microservices-patterns   7      0.623       ❌
#5    cloud-deployment.md      2      0.593       ❌
...   (56 more chunks)         ...    < 0.59      ❌
```

### HNSW Index

The **Hierarchical Navigable Small World (HNSW)** index is an approximate nearest neighbor algorithm that makes vector search fast:

- **m = 16** — number of bi-directional links per node (higher = more accurate, more memory)
- **ef_construction = 64** — size of dynamic candidate list during index building
- **Algorithm:** `vector_cosine_ops` — optimized for cosine distance

Without this index, search would require comparing the query against all 61 vectors sequentially. With HNSW, it navigates a graph structure to find approximate nearest neighbors in O(log n) time.

---

## Database Schema

### PostgreSQL + pgvector

**Database:** `ragdb` on `localhost:5432`
**Extension:** `pgvector` (enables `vector` column type and similarity operators)

### document_chunks Table

```sql
CREATE TABLE document_chunks (
  id             BIGSERIAL PRIMARY KEY,
  document_name  TEXT NOT NULL,         -- source file name
  content        TEXT NOT NULL,         -- chunk text content
  chunk_index    INTEGER NOT NULL,      -- position in document (0-based)
  embedding      vector(768),           -- 768-dim embedding from nomic-embed-text
  created_at     TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);
```

### Indexes

| Index | Type | Columns | Purpose |
|-------|------|---------|---------|
| `idx_document_chunks_embedding` | HNSW (`vector_cosine_ops`) | `embedding` | Fast approximate nearest neighbor search |
| `idx_document_chunks_name` | B-tree | `document_name` | Fast lookup/deletion by document name |

### Auto-Migration

`VectorStoreService.initializeSchema()` checks the existing table's vector dimension at startup. If it doesn't match the configured dimension (e.g., switching from 1536 to 768), it automatically drops and recreates the table.

---

## Configuration

### application.conf

```hocon
rag {
  ollama {
    base-url = "http://localhost:11434"
    base-url = ${?OLLAMA_BASE_URL}         # env var override

    embedding-model = "nomic-embed-text"
    chat-model = "qwen2.5:0.5b"
  }

  postgres {
    jdbc-url = "jdbc:postgresql://localhost:5432/ragdb"
    jdbc-url = ${?POSTGRES_JDBC_URL}

    username = "raguser"
    username = ${?POSTGRES_USERNAME}

    password = "ragpass"
    password = ${?POSTGRES_PASSWORD}
  }

  embedding {
    dimension = 768    # must match embedding model output
  }
}
```

### LLM Inference Parameters

| Parameter | Value | Effect |
|-----------|-------|--------|
| `temperature` | 0.2 | Low randomness for factual, consistent answers |
| `num_predict` | 150 | Maximum tokens in generated answer |
| `num_ctx` | 1024 | Context window size (input + output) |
| `stream` | false | Wait for complete response |
| `TOP_K` | 2 | Number of chunks retrieved from vector DB |
| `MIN_SIMILARITY` | 0.3 | Minimum cosine similarity threshold |

---

## Service Class Reference

### Package Structure

```
com.example.rag/
├── RagServiceSetup.java          # @Setup - dependency wiring
├── domain/
│   ├── AskRequest.java           # record(question)
│   ├── AskResponse.java          # record(answer, sources[])
│   ├── DocumentChunk.java        # record(id, documentName, content, chunkIndex, embedding)
│   ├── IngestResponse.java       # record(documentsProcessed, chunksCreated, message)
│   └── SearchResult.java         # record(documentName, content, similarity)
├── endpoint/
│   └── RagEndpoint.java          # @HttpEndpoint - REST API
└── service/
    ├── RagService.java           # RAG pipeline orchestrator
    ├── DocumentIngestionService.java  # Chunking + ingestion
    ├── EmbeddingService.java     # Ollama embedding client
    └── VectorStoreService.java   # pgvector CRUD + search
```

### Service Responsibilities

| Service | Responsibility |
|---------|---------------|
| **RagServiceSetup** | Reads config, constructs all services, registers with DependencyProvider |
| **RagEndpoint** | HTTP endpoint: routes requests to services, validates input |
| **RagService** | Orchestrates the full RAG pipeline (embed → search → context → chat → response) |
| **DocumentIngestionService** | Loads documents, chunks text, coordinates embedding + storage |
| **EmbeddingService** | HTTP client for Ollama `/api/embed` endpoint |
| **VectorStoreService** | PostgreSQL/pgvector operations: schema init, store, search, delete |
