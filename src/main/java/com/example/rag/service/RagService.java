package com.example.rag.service;

import com.example.rag.domain.AskResponse;
import com.example.rag.domain.SearchResult;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * Orchestrates the RAG pipeline:
 * 1. Converts user question to embedding
 * 2. Searches vector store for relevant documents
 * 3. Sends question + context to Ollama chat model
 * 4. Returns the generated answer with source references
 */
public class RagService {

  private static final Logger log = LoggerFactory.getLogger(RagService.class);

  private final EmbeddingService embeddingService;
  private final VectorStoreService vectorStore;
  private final String baseUrl;
  private final String chatModel;
  private final ObjectMapper objectMapper;

  private static final int TOP_K = 2;
  private static final double MIN_SIMILARITY = 0.3;

  public RagService(EmbeddingService embeddingService, VectorStoreService vectorStore,
                    String baseUrl, String chatModel) {
    this.embeddingService = embeddingService;
    this.vectorStore = vectorStore;
    this.baseUrl = baseUrl;
    this.chatModel = chatModel;
    this.objectMapper = new ObjectMapper();
  }

  /**
   * Process a user question through the full RAG pipeline.
   */
  public AskResponse ask(String question) {
    log.info("Processing question: {}", question);

    // Step 1: Convert question to embedding
    float[] queryEmbedding = embeddingService.embed(question);
    log.info("Generated query embedding (dimension={})", queryEmbedding.length);

    // Step 2: Search vector store for relevant chunks
    List<SearchResult> searchResults = vectorStore.search(queryEmbedding, TOP_K, MIN_SIMILARITY);
    log.info("Found {} relevant document chunks", searchResults.size());

    if (searchResults.isEmpty()) {
      return new AskResponse(
          "I couldn't find any relevant information in the knowledge base to answer your question. "
              + "Please try rephrasing or ask about topics covered in the ingested documents.",
          List.of()
      );
    }

    // Step 3: Build context from retrieved documents
    String context = buildContext(searchResults);

    // Step 4: Send to LLM with context
    String answer = callChatModel(question, context);

    // Step 5: Build response with source references
    List<AskResponse.SourceDocument> sources = searchResults.stream()
        .map(sr -> new AskResponse.SourceDocument(sr.documentName(), sr.similarity()))
        .distinct()
        .toList();

    return new AskResponse(answer, sources);
  }

  private String buildContext(List<SearchResult> results) {
    StringBuilder sb = new StringBuilder();
    sb.append("Use the following context to answer the question. ");
    sb.append("Only use information from the provided context. ");
    sb.append("If the context doesn't contain enough information, say so.\n\n");
    sb.append("--- CONTEXT ---\n\n");

    for (int i = 0; i < results.size(); i++) {
      SearchResult result = results.get(i);
      sb.append("[Source: %s | Relevance: %.2f]\n".formatted(
          result.documentName(), result.similarity()));
      sb.append(result.content());
      sb.append("\n\n");
    }

    sb.append("--- END CONTEXT ---\n");
    return sb.toString();
  }

  private String callChatModel(String question, String context) {
    try {
      ObjectNode requestBody = objectMapper.createObjectNode();
      requestBody.put("model", chatModel);
      requestBody.put("stream", false);

      ObjectNode options = requestBody.putObject("options");
      options.put("temperature", 0.2);
      options.put("num_predict", 150);
      options.put("num_ctx", 1024);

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
        try (InputStream es = conn.getErrorStream()) {
          errorBody = es != null ? new String(es.readAllBytes(), StandardCharsets.UTF_8) : "no body";
        }
        log.error("Ollama chat API error (status {}): {}", statusCode, errorBody);
        throw new RuntimeException("Ollama chat API error: " + statusCode);
      }

      JsonNode responseJson;
      try (InputStream is = conn.getInputStream()) {
        responseJson = objectMapper.readTree(is);
      }

      String answer = responseJson
          .get("message").get("content")
          .asText();

      log.info("Generated answer ({} chars)", answer.length());
      return answer;

    } catch (RuntimeException e) {
      throw e;
    } catch (Exception e) {
      throw new RuntimeException("Failed to call chat model", e);
    }
  }
}
