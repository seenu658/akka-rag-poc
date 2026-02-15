package com.example.rag;

import akka.javasdk.DependencyProvider;
import akka.javasdk.ServiceSetup;
import akka.javasdk.annotations.Setup;
import akka.javasdk.client.ComponentClient;
import com.example.rag.service.DocumentIngestionService;
import com.example.rag.service.EmbeddingService;
import com.example.rag.service.RagService;
import com.example.rag.service.StreamingRagService;
import com.example.rag.service.VectorStoreService;
import com.typesafe.config.Config;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Application setup and dependency wiring for the RAG POC service.
 */
@Setup
public class RagServiceSetup implements ServiceSetup {

  private static final Logger log = LoggerFactory.getLogger(RagServiceSetup.class);

  private final Config config;

  public RagServiceSetup(ComponentClient componentClient, Config config) {
    this.config = config;
  }

  @Override
  public DependencyProvider createDependencyProvider() {
    log.info("Initializing RAG service dependencies...");

    // Read configuration
    String ollamaBaseUrl = config.getString("rag.ollama.base-url");
    String embeddingModel = config.getString("rag.ollama.embedding-model");
    String chatModel = config.getString("rag.ollama.chat-model");

    String jdbcUrl = config.getString("rag.postgres.jdbc-url");
    String dbUser = config.getString("rag.postgres.username");
    String dbPassword = config.getString("rag.postgres.password");

    int embeddingDimension = config.getInt("rag.embedding.dimension");

    // Create services
    EmbeddingService embeddingService = new EmbeddingService(
        ollamaBaseUrl, embeddingModel);

    VectorStoreService vectorStore = new VectorStoreService(
        jdbcUrl, dbUser, dbPassword, embeddingDimension);

    DocumentIngestionService ingestionService = new DocumentIngestionService(
        embeddingService, vectorStore);

    RagService ragService = new RagService(
        embeddingService, vectorStore, ollamaBaseUrl, chatModel);

    StreamingRagService streamingRagService = new StreamingRagService(
        embeddingService, vectorStore, ollamaBaseUrl, chatModel);

    log.info("RAG service dependencies initialized successfully");
    log.info("  Ollama URL: {}", ollamaBaseUrl);
    log.info("  Embedding model: {}", embeddingModel);
    log.info("  Chat model: {}", chatModel);
    log.info("  Vector dimension: {}", embeddingDimension);
    log.info("  Database: {}", jdbcUrl);

    // Register dependencies for injection into endpoints
    return new DependencyProvider() {
      @SuppressWarnings("unchecked")
      @Override
      public <T> T getDependency(Class<T> clazz) {
        if (clazz == RagService.class) return (T) ragService;
        if (clazz == StreamingRagService.class) return (T) streamingRagService;
        if (clazz == DocumentIngestionService.class) return (T) ingestionService;
        if (clazz == VectorStoreService.class) return (T) vectorStore;
        if (clazz == EmbeddingService.class) return (T) embeddingService;
        throw new IllegalArgumentException("No dependency registered for: " + clazz.getName());
      }
    };
  }
}
