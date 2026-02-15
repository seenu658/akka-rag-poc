package com.example.rag.service;

import com.example.rag.domain.DocumentChunk;
import com.example.rag.domain.SearchResult;
import com.pgvector.PGvector;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.sql.*;
import java.util.ArrayList;
import java.util.List;

/**
 * Service for storing and querying document embeddings using PostgreSQL + pgvector.
 */
public class VectorStoreService {

  private static final Logger log = LoggerFactory.getLogger(VectorStoreService.class);

  private final HikariDataSource dataSource;
  private final int embeddingDimension;

  public VectorStoreService(String jdbcUrl, String username, String password, int embeddingDimension) {
    this.embeddingDimension = embeddingDimension;

    HikariConfig config = new HikariConfig();
    config.setJdbcUrl(jdbcUrl);
    config.setUsername(username);
    config.setPassword(password);
    config.setMaximumPoolSize(10);
    config.setMinimumIdle(2);

    this.dataSource = new HikariDataSource(config);
    initializeSchema();
  }

  private void initializeSchema() {
    try (Connection conn = dataSource.getConnection()) {
      PGvector.addVectorType(conn);

      try (Statement stmt = conn.createStatement()) {
        // Enable pgvector extension
        stmt.execute("CREATE EXTENSION IF NOT EXISTS vector");

        // Check if table exists with a different vector dimension and drop if so
        try (ResultSet rs = stmt.executeQuery("""
            SELECT atttypmod FROM pg_attribute
            JOIN pg_class ON pg_attribute.attrelid = pg_class.oid
            WHERE pg_class.relname = 'document_chunks'
              AND pg_attribute.attname = 'embedding'
            """)) {
          if (rs.next()) {
            int existingDimension = rs.getInt("atttypmod");
            if (existingDimension != embeddingDimension) {
              log.warn("Vector dimension changed from {} to {}. Dropping and recreating table.",
                  existingDimension, embeddingDimension);
              stmt.execute("DROP TABLE IF EXISTS document_chunks");
            }
          }
        }

        // Create documents table with vector column
        stmt.execute("""
            CREATE TABLE IF NOT EXISTS document_chunks (
              id BIGSERIAL PRIMARY KEY,
              document_name TEXT NOT NULL,
              content TEXT NOT NULL,
              chunk_index INTEGER NOT NULL,
              embedding vector(%d),
              created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
            )
            """.formatted(embeddingDimension));

        // Create HNSW index for cosine similarity search
        stmt.execute("""
            CREATE INDEX IF NOT EXISTS idx_document_chunks_embedding
            ON document_chunks
            USING hnsw (embedding vector_cosine_ops)
            WITH (m = 16, ef_construction = 64)
            """);

        // Index on document name for lookups
        stmt.execute("""
            CREATE INDEX IF NOT EXISTS idx_document_chunks_name
            ON document_chunks (document_name)
            """);
      }

      log.info("Vector store schema initialized (dimension={})", embeddingDimension);
    } catch (SQLException e) {
      throw new RuntimeException("Failed to initialize vector store schema", e);
    }
  }

  /**
   * Store a document chunk with its embedding.
   */
  public void storeChunk(DocumentChunk chunk) {
    String sql = "INSERT INTO document_chunks (document_name, content, chunk_index, embedding) VALUES (?, ?, ?, ?)";

    try (Connection conn = dataSource.getConnection()) {
      PGvector.addVectorType(conn);
      try (PreparedStatement stmt = conn.prepareStatement(sql)) {
        stmt.setString(1, chunk.documentName());
        stmt.setString(2, chunk.content());
        stmt.setInt(3, chunk.chunkIndex());
        stmt.setObject(4, new PGvector(chunk.embedding()));
        stmt.executeUpdate();
      }
    } catch (SQLException e) {
      throw new RuntimeException("Failed to store chunk: " + chunk.documentName(), e);
    }
  }

  /**
   * Store multiple chunks in a batch.
   */
  public void storeChunks(List<DocumentChunk> chunks) {
    String sql = "INSERT INTO document_chunks (document_name, content, chunk_index, embedding) VALUES (?, ?, ?, ?)";

    try (Connection conn = dataSource.getConnection()) {
      PGvector.addVectorType(conn);
      conn.setAutoCommit(false);

      try (PreparedStatement stmt = conn.prepareStatement(sql)) {
        for (DocumentChunk chunk : chunks) {
          stmt.setString(1, chunk.documentName());
          stmt.setString(2, chunk.content());
          stmt.setInt(3, chunk.chunkIndex());
          stmt.setObject(4, new PGvector(chunk.embedding()));
          stmt.addBatch();
        }
        stmt.executeBatch();
        conn.commit();
      } catch (SQLException e) {
        conn.rollback();
        throw e;
      }
    } catch (SQLException e) {
      throw new RuntimeException("Failed to store chunk batch", e);
    }
  }

  /**
   * Search for the most similar document chunks using cosine similarity.
   */
  public List<SearchResult> search(float[] queryEmbedding, int topK, double minSimilarity) {
    String sql = """
        SELECT document_name, content,
               1 - (embedding <=> ?) AS similarity
        FROM document_chunks
        WHERE 1 - (embedding <=> ?) >= ?
        ORDER BY embedding <=> ?
        LIMIT ?
        """;

    List<SearchResult> results = new ArrayList<>();

    try (Connection conn = dataSource.getConnection()) {
      PGvector.addVectorType(conn);
      try (PreparedStatement stmt = conn.prepareStatement(sql)) {
        PGvector vector = new PGvector(queryEmbedding);
        stmt.setObject(1, vector);
        stmt.setObject(2, vector);
        stmt.setDouble(3, minSimilarity);
        stmt.setObject(4, vector);
        stmt.setInt(5, topK);

        try (ResultSet rs = stmt.executeQuery()) {
          while (rs.next()) {
            results.add(new SearchResult(
                rs.getString("document_name"),
                rs.getString("content"),
                rs.getDouble("similarity")
            ));
          }
        }
      }
    } catch (SQLException e) {
      throw new RuntimeException("Failed to search vector store", e);
    }

    log.info("Vector search returned {} results", results.size());
    return results;
  }

  /**
   * Delete all chunks for a given document.
   */
  public void deleteDocument(String documentName) {
    try (Connection conn = dataSource.getConnection();
         PreparedStatement stmt = conn.prepareStatement(
             "DELETE FROM document_chunks WHERE document_name = ?")) {
      stmt.setString(1, documentName);
      int deleted = stmt.executeUpdate();
      log.info("Deleted {} chunks for document: {}", deleted, documentName);
    } catch (SQLException e) {
      throw new RuntimeException("Failed to delete document: " + documentName, e);
    }
  }

  /**
   * Get the count of stored chunks.
   */
  public int getChunkCount() {
    try (Connection conn = dataSource.getConnection();
         Statement stmt = conn.createStatement();
         ResultSet rs = stmt.executeQuery("SELECT COUNT(*) FROM document_chunks")) {
      rs.next();
      return rs.getInt(1);
    } catch (SQLException e) {
      throw new RuntimeException("Failed to count chunks", e);
    }
  }

  public void close() {
    dataSource.close();
  }
}
