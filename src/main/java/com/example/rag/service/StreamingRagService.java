package com.example.rag.service;

import com.example.rag.domain.SearchResult;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

/**
 * Streaming version of the RAG pipeline.
 * Emits SSE events as each step completes and streams tokens from Ollama.
 */
public class StreamingRagService {

  private static final Logger log = LoggerFactory.getLogger(StreamingRagService.class);

  private final EmbeddingService embeddingService;
  private final VectorStoreService vectorStore;
  private final String baseUrl;
  private final String chatModel;
  private final ObjectMapper objectMapper;

  private static final int TOP_K = 2;
  private static final double MIN_SIMILARITY = 0.3;

  public StreamingRagService(EmbeddingService embeddingService, VectorStoreService vectorStore,
                             String baseUrl, String chatModel) {
    this.embeddingService = embeddingService;
    this.vectorStore = vectorStore;
    this.baseUrl = baseUrl;
    this.chatModel = chatModel;
    this.objectMapper = new ObjectMapper();
  }

  /**
   * Represents a Server-Sent Event to emit to the client.
   */
  public record SseEvent(String eventType, String data) {}

  /**
   * Execute the RAG pipeline asynchronously, emitting SSE events via the callback.
   */
  public CompletableFuture<Void> askStreaming(String question, Consumer<SseEvent> emitter) {
    return CompletableFuture.runAsync(() -> {
      try {
        log.info("Streaming RAG pipeline for: {}", question);

        // Step 1: Embed the question
        emitter.accept(new SseEvent("status",
            toJson("step", "embedding", "message", "Converting question to vector...")));

        float[] queryEmbedding = embeddingService.embed(question);

        emitter.accept(new SseEvent("status",
            toJson("step", "embedded", "message",
                "Generated %d-dimensional embedding".formatted(queryEmbedding.length))));

        // Step 2: Vector search
        emitter.accept(new SseEvent("status",
            toJson("step", "searching", "message", "Searching knowledge base...")));

        List<SearchResult> results = vectorStore.search(queryEmbedding, TOP_K, MIN_SIMILARITY);

        // Step 3: Send sources
        List<ObjectNode> sourceList = new ArrayList<>();
        for (SearchResult r : results) {
          ObjectNode src = objectMapper.createObjectNode();
          src.put("documentName", r.documentName());
          src.put("relevanceScore", r.similarity());
          sourceList.add(src);
        }
        ArrayNode sourcesArray = objectMapper.createArrayNode();
        sourceList.forEach(sourcesArray::add);
        emitter.accept(new SseEvent("sources", sourcesArray.toString()));

        if (results.isEmpty()) {
          emitter.accept(new SseEvent("token",
              toJson("text", "I couldn't find any relevant information in the knowledge base.")));
          emitter.accept(new SseEvent("done", toJson("totalTokens", "0")));
          return;
        }

        emitter.accept(new SseEvent("status",
            toJson("step", "generating", "message",
                "Found %d relevant chunks. Generating answer...".formatted(results.size()))));

        // Step 4: Stream from Ollama chat
        String context = buildContext(results);
        streamChatModel(question, context, emitter);

      } catch (Exception e) {
        log.error("Streaming RAG error", e);
        emitter.accept(new SseEvent("error", toJson("message", e.getMessage())));
      }
    });
  }

  private void streamChatModel(String question, String context, Consumer<SseEvent> emitter) {
    try {
      ObjectNode requestBody = objectMapper.createObjectNode();
      requestBody.put("model", chatModel);
      requestBody.put("stream", true);

      ObjectNode options = requestBody.putObject("options");
      options.put("temperature", 0.2);
      options.put("num_predict", 256);
      options.put("num_ctx", 2048);

      ArrayNode messages = requestBody.putArray("messages");

      ObjectNode systemMsg = messages.addObject();
      systemMsg.put("role", "system");
      systemMsg.put("content",
          "You are a helpful assistant that answers questions based on provided context. "
              + "Always ground your answers in the provided context. "
              + "If the context doesn't contain relevant information, clearly state that. "
              + "Be concise and accurate.");

      ObjectNode userMsg = messages.addObject();
      userMsg.put("role", "user");
      userMsg.put("content", context + "\n\nQuestion: " + question);

      byte[] requestBytes = objectMapper.writeValueAsBytes(requestBody);

      HttpURLConnection conn = (HttpURLConnection)
          new URL(baseUrl + "/api/chat").openConnection();
      conn.setRequestMethod("POST");
      conn.setRequestProperty("Content-Type", "application/json");
      conn.setDoOutput(true);
      conn.setConnectTimeout(30000);
      conn.setReadTimeout(300000);

      try (OutputStream os = conn.getOutputStream()) {
        os.write(requestBytes);
      }

      int statusCode = conn.getResponseCode();
      if (statusCode != 200) {
        String errorBody;
        try (var es = conn.getErrorStream()) {
          errorBody = es != null ? new String(es.readAllBytes(), StandardCharsets.UTF_8) : "no body";
        }
        throw new RuntimeException("Ollama chat API error (status %d): %s".formatted(statusCode, errorBody));
      }

      // Read streaming response line by line
      // Ollama sends one JSON object per line: {"message":{"content":"token"},"done":false}
      int tokenCount = 0;
      try (BufferedReader reader = new BufferedReader(
          new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) {
        String line;
        while ((line = reader.readLine()) != null) {
          if (line.isBlank()) continue;

          JsonNode chunk = objectMapper.readTree(line);
          boolean done = chunk.path("done").asBoolean(false);

          if (!done) {
            String token = chunk.path("message").path("content").asText("");
            if (!token.isEmpty()) {
              emitter.accept(new SseEvent("token", toJson("text", token)));
              tokenCount++;
            }
          } else {
            // Final message with stats
            emitter.accept(new SseEvent("done",
                toJson("totalTokens", String.valueOf(tokenCount))));
            log.info("Streamed {} tokens", tokenCount);
          }
        }
      }

    } catch (RuntimeException e) {
      throw e;
    } catch (Exception e) {
      throw new RuntimeException("Failed to stream chat model", e);
    }
  }

  private String buildContext(List<SearchResult> results) {
    StringBuilder sb = new StringBuilder();
    sb.append("Use the following context to answer the question. ");
    sb.append("Only use information from the provided context. ");
    sb.append("If the context doesn't contain enough information, say so.\n\n");
    sb.append("--- CONTEXT ---\n\n");

    for (SearchResult result : results) {
      sb.append("[Source: %s | Relevance: %.2f]\n".formatted(
          result.documentName(), result.similarity()));
      sb.append(result.content());
      sb.append("\n\n");
    }

    sb.append("--- END CONTEXT ---\n");
    return sb.toString();
  }

  private String toJson(String key, String value) {
    try {
      ObjectNode node = objectMapper.createObjectNode();
      node.put(key, value);
      return objectMapper.writeValueAsString(node);
    } catch (Exception e) {
      return "{\"" + key + "\":\"" + value + "\"}";
    }
  }

  private String toJson(String key1, String value1, String key2, String value2) {
    try {
      ObjectNode node = objectMapper.createObjectNode();
      node.put(key1, value1);
      node.put(key2, value2);
      return objectMapper.writeValueAsString(node);
    } catch (Exception e) {
      return "{}";
    }
  }
}
