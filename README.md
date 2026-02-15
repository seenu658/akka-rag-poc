# Akka RAG POC

A Proof of Concept implementing **Retrieval Augmented Generation (RAG)** using:

- **Akka SDK** (Java) - Application framework with HTTP endpoints
- **PostgreSQL + pgvector** - Vector database for document embeddings
- **OpenAI API** - Embeddings (`text-embedding-3-small`) and Chat (`gpt-4o-mini`)

## Architecture

```
User Question
    |
    v
[HTTP Endpoint: POST /api/ask]
    |
    v
[EmbeddingService] -- converts question to 1536-dim vector
    |
    v
[VectorStoreService] -- cosine similarity search in pgvector
    |
    v
[RagService] -- builds prompt with retrieved context
    |
    v
[OpenAI Chat API] -- generates grounded answer
    |
    v
Response (answer + source references)
```

## Prerequisites

- Java 21+
- Maven 3.9+
- Docker & Docker Compose
- OpenAI API key

## Quick Start

### 1. Start PostgreSQL with pgvector

```bash
docker compose up -d
```

This starts PostgreSQL 16 with the pgvector extension on port 5432.

### 2. Set your OpenAI API key

```bash
export OPENAI_API_KEY=sk-your-key-here
```

### 3. Build and run

```bash
mvn compile exec:java
```

Or using the Akka Maven plugin:

```bash
mvn compile
mvn exec:java -Dexec.mainClass="akka.javasdk.Main"
```

### 4. Ingest sample documents

The project includes 4 sample markdown documents about Akka, microservices, event sourcing, and cloud deployment.

```bash
curl -X POST http://localhost:9000/api/ingest
```

Response:
```json
{
  "documentsProcessed": 4,
  "chunksCreated": 42,
  "message": "Successfully ingested 4 documents into 42 chunks"
}
```

### 5. Ask questions

```bash
curl -X POST http://localhost:9000/api/ask \
  -H "Content-Type: application/json" \
  -d '{"question": "What is event sourcing and how does it work with Akka?"}'
```

Response:
```json
{
  "answer": "Event Sourcing is a pattern where state changes are captured as a sequence of immutable events...",
  "sources": [
    {"documentName": "event-sourcing.md", "relevanceScore": 0.89},
    {"documentName": "akka-overview.md", "relevanceScore": 0.72}
  ]
}
```

### 6. Check status

```bash
curl http://localhost:9000/api/status
```

## Project Structure

```
akka-rag-poc/
├── pom.xml                           # Maven build with Akka SDK parent
├── docker-compose.yml                # PostgreSQL + pgvector
├── src/main/java/com/example/rag/
│   ├── RagServiceSetup.java          # Akka @Setup - dependency wiring
│   ├── domain/
│   │   ├── AskRequest.java           # Question input
│   │   ├── AskResponse.java          # Answer + sources output
│   │   ├── DocumentChunk.java        # Chunk with embedding
│   │   ├── IngestResponse.java       # Ingestion result
│   │   └── SearchResult.java         # Vector search result
│   ├── service/
│   │   ├── EmbeddingService.java     # OpenAI Embeddings API client
│   │   ├── VectorStoreService.java   # pgvector CRUD + similarity search
│   │   ├── DocumentIngestionService.java  # Load, chunk, embed, store
│   │   └── RagService.java           # RAG pipeline orchestrator
│   └── endpoint/
│       └── RagEndpoint.java          # HTTP API (ask, ingest, status)
├── src/main/resources/
│   ├── application.conf              # Configuration
│   └── md-docs/                      # Sample documents
│       ├── manifest.txt
│       ├── akka-overview.md
│       ├── microservices-patterns.md
│       ├── event-sourcing.md
│       └── cloud-deployment.md
└── .env.example                      # Environment variables template
```

## How the RAG Pipeline Works

1. **Ingestion** (`POST /api/ingest`):
   - Reads markdown/text files from `src/main/resources/md-docs/`
   - Splits documents into overlapping chunks (~500 chars with 100 char overlap)
   - Calls OpenAI Embeddings API to convert each chunk to a 1536-dimension vector
   - Stores chunks + vectors in PostgreSQL using pgvector

2. **Querying** (`POST /api/ask`):
   - Converts the user's question to a vector using the same embedding model
   - Performs cosine similarity search in pgvector to find top-5 relevant chunks
   - Builds a prompt combining the retrieved context with the question
   - Sends to OpenAI Chat API (gpt-4o-mini) with instructions to answer from context only
   - Returns the answer along with source document references and relevance scores

## Configuration

All configuration is in `src/main/resources/application.conf`. Override via environment variables:

| Variable | Default | Description |
|----------|---------|-------------|
| `OPENAI_API_KEY` | (required) | OpenAI API key |
| `POSTGRES_JDBC_URL` | `jdbc:postgresql://localhost:5432/ragdb` | PostgreSQL URL |
| `POSTGRES_USERNAME` | `raguser` | DB username |
| `POSTGRES_PASSWORD` | `ragpass` | DB password |

## Sample Questions to Try

- "What is event sourcing and how does Akka implement it?"
- "Explain the Circuit Breaker pattern"
- "How do you deploy Akka applications to Kubernetes?"
- "What are the benefits of using actors for concurrency?"
- "What is CQRS and how does it relate to event sourcing?"
- "What deployment strategies are available for microservices?"
