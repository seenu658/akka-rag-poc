package com.example.rag.endpoint;

import akka.NotUsed;
import akka.javasdk.annotations.Acl;
import akka.javasdk.annotations.http.Get;
import akka.javasdk.annotations.http.HttpEndpoint;
import akka.javasdk.annotations.http.Post;
import akka.javasdk.http.AbstractHttpEndpoint;
import akka.javasdk.http.HttpResponses;
import akka.http.javadsl.model.HttpResponse;
import akka.http.javadsl.model.sse.ServerSentEvent;
import akka.stream.javadsl.Source;
import akka.stream.OverflowStrategy;
import com.example.rag.domain.AskRequest;
import com.example.rag.domain.AskResponse;
import com.example.rag.domain.IngestResponse;
import com.example.rag.service.DocumentIngestionService;
import com.example.rag.service.RagService;
import com.example.rag.service.StreamingRagService;
import com.example.rag.service.VectorStoreService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * HTTP endpoint exposing the RAG functionality.
 *
 * POST /api/ask           - Ask a question (synchronous RAG pipeline)
 * POST /api/ask/stream    - Ask a question (SSE streaming RAG pipeline)
 * POST /api/ingest        - Ingest sample documents from classpath
 * GET  /api/status        - Check system status
 */
@HttpEndpoint("/api")
@Acl(allow = @Acl.Matcher(principal = Acl.Principal.ALL))
public class RagEndpoint extends AbstractHttpEndpoint {

  private static final Logger log = LoggerFactory.getLogger(RagEndpoint.class);

  private final RagService ragService;
  private final StreamingRagService streamingRagService;
  private final DocumentIngestionService ingestionService;
  private final VectorStoreService vectorStore;

  public RagEndpoint(RagService ragService,
                     StreamingRagService streamingRagService,
                     DocumentIngestionService ingestionService,
                     VectorStoreService vectorStore) {
    this.ragService = ragService;
    this.streamingRagService = streamingRagService;
    this.ingestionService = ingestionService;
    this.vectorStore = vectorStore;
  }

  /**
   * Ask a question - triggers the full RAG pipeline (synchronous).
   */
  @Post("/ask")
  public AskResponse ask(AskRequest request) {
    if (request.question() == null || request.question().isBlank()) {
      throw new IllegalArgumentException("Question cannot be empty");
    }

    log.info("Received question: {}", request.question());
    return ragService.ask(request.question());
  }

  /**
   * Ask a question with Server-Sent Events streaming.
   * Streams status updates, sources, and answer tokens in real-time.
   *
   * SSE event types:
   *   - status:  pipeline progress updates
   *   - sources: retrieved document sources with relevance scores
   *   - token:   individual answer tokens (streamed from LLM)
   *   - error:   error information
   *   - done:    completion signal with stats
   */
  @Post("/ask/stream")
  public HttpResponse askStream(AskRequest request) {
    if (request.question() == null || request.question().isBlank()) {
      throw new IllegalArgumentException("Question cannot be empty");
    }

    log.info("Received streaming question: {}", request.question());

    // Create an Akka Source that emits ServerSentEvents
    Source<ServerSentEvent, NotUsed> eventSource = Source.<ServerSentEvent>queue(256, OverflowStrategy.backpressure())
        .mapMaterializedValue(queue -> {
          // Run the streaming pipeline asynchronously, pushing events to the queue
          streamingRagService.askStreaming(request.question(), sseEvent -> {
            ServerSentEvent event = ServerSentEvent.create(
                sseEvent.data(), sseEvent.eventType());
            queue.offer(event);
          }).whenComplete((result, error) -> {
            if (error != null) {
              log.error("Streaming pipeline error", error);
              queue.offer(ServerSentEvent.create(
                  "{\"message\":\"" + error.getMessage() + "\"}", "error"));
            }
            queue.complete();
          });
          return NotUsed.getInstance();
        });

    return HttpResponses.serverSentEvents(eventSource);
  }

  /**
   * Ingest the sample documents from the classpath into the vector DB.
   */
  @Post("/ingest")
  public IngestResponse ingest() {
    log.info("Starting document ingestion from classpath...");

    DocumentIngestionService.IngestResult result =
        ingestionService.ingestFromClasspath("md-docs");

    return new IngestResponse(
        result.documentsProcessed(),
        result.chunksCreated(),
        "Successfully ingested %d documents into %d chunks".formatted(
            result.documentsProcessed(), result.chunksCreated())
    );
  }

  /**
   * Health/status check - returns the number of chunks in the vector store.
   */
  @Get("/status")
  public StatusResponse status() {
    int chunkCount = vectorStore.getChunkCount();
    return new StatusResponse("ok", chunkCount);
  }

  public record StatusResponse(String status, int totalChunks) {}
}
