package com.example.rag.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Service for generating text embeddings using Ollama's embedding API.
 */
public class EmbeddingService {

  private static final Logger log = LoggerFactory.getLogger(EmbeddingService.class);

  private final String baseUrl;
  private final String model;
  private final ObjectMapper objectMapper;

  public EmbeddingService(String baseUrl, String model) {
    this.baseUrl = baseUrl;
    this.model = model;
    this.objectMapper = new ObjectMapper();
  }

  /**
   * Generate embedding for a single text input.
   */
  public float[] embed(String text) {
    List<float[]> results = embedBatch(List.of(text));
    return results.getFirst();
  }

  /**
   * Generate embeddings for multiple texts, one at a time.
   */
  public List<float[]> embedBatch(List<String> texts) {
    List<float[]> allEmbeddings = new ArrayList<>();
    for (int i = 0; i < texts.size(); i++) {
      log.debug("Embedding chunk {}/{}", i + 1, texts.size());
      float[] embedding = embedSingle(texts.get(i));
      allEmbeddings.add(embedding);
    }
    log.info("Generated {} embeddings (model={}, dimension={})",
        allEmbeddings.size(), model,
        allEmbeddings.isEmpty() ? 0 : allEmbeddings.getFirst().length);
    return allEmbeddings;
  }

  private float[] embedSingle(String text) {
    try {
      ObjectNode requestBody = objectMapper.createObjectNode();
      requestBody.put("model", model);
      requestBody.put("input", text);

      byte[] requestBytes = objectMapper.writeValueAsBytes(requestBody);

      HttpURLConnection conn = (HttpURLConnection)
          new URL(baseUrl + "/api/embed").openConnection();
      conn.setRequestMethod("POST");
      conn.setRequestProperty("Content-Type", "application/json");
      conn.setDoOutput(true);
      conn.setConnectTimeout(30000);
      conn.setReadTimeout(120000);

      try (OutputStream os = conn.getOutputStream()) {
        os.write(requestBytes);
      }

      int statusCode = conn.getResponseCode();
      if (statusCode != 200) {
        String errorBody;
        try (InputStream es = conn.getErrorStream()) {
          errorBody = es != null ? new String(es.readAllBytes(), StandardCharsets.UTF_8) : "no body";
        }
        throw new RuntimeException(
            "Ollama embed API error (status %d): %s".formatted(statusCode, errorBody));
      }

      JsonNode responseJson;
      try (InputStream is = conn.getInputStream()) {
        responseJson = objectMapper.readTree(is);
      }

      // Ollama returns: { "embeddings": [[0.1, 0.2, ...]] }
      JsonNode embeddingArray = responseJson.get("embeddings").get(0);
      float[] embedding = new float[embeddingArray.size()];
      for (int i = 0; i < embeddingArray.size(); i++) {
        embedding[i] = (float) embeddingArray.get(i).asDouble();
      }

      return embedding;

    } catch (RuntimeException e) {
      throw e;
    } catch (Exception e) {
      throw new RuntimeException("Failed to generate embedding", e);
    }
  }

  public String getModel() {
    return model;
  }
}
