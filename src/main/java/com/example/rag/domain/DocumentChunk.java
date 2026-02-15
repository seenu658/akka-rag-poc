package com.example.rag.domain;

/**
 * Represents a chunk of a document stored in the vector database.
 */
public record DocumentChunk(
    String id,
    String documentName,
    String content,
    int chunkIndex,
    float[] embedding
) {
  public DocumentChunk(String documentName, String content, int chunkIndex) {
    this(null, documentName, content, chunkIndex, null);
  }

  public DocumentChunk withEmbedding(float[] embedding) {
    return new DocumentChunk(id, documentName, content, chunkIndex, embedding);
  }

  public DocumentChunk withId(String id) {
    return new DocumentChunk(id, documentName, content, chunkIndex, embedding);
  }
}
