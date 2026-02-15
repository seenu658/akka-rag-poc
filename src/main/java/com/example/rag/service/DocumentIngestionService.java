package com.example.rag.service;

import com.example.rag.domain.DocumentChunk;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Service for loading documents, chunking them, generating embeddings,
 * and storing them in the vector database.
 */
public class DocumentIngestionService {

  private static final Logger log = LoggerFactory.getLogger(DocumentIngestionService.class);

  private static final int DEFAULT_CHUNK_SIZE = 500;     // characters
  private static final int DEFAULT_CHUNK_OVERLAP = 100;  // characters overlap between chunks

  private final EmbeddingService embeddingService;
  private final VectorStoreService vectorStore;
  private final int chunkSize;
  private final int chunkOverlap;

  public DocumentIngestionService(EmbeddingService embeddingService, VectorStoreService vectorStore) {
    this(embeddingService, vectorStore, DEFAULT_CHUNK_SIZE, DEFAULT_CHUNK_OVERLAP);
  }

  public DocumentIngestionService(EmbeddingService embeddingService, VectorStoreService vectorStore,
                                  int chunkSize, int chunkOverlap) {
    this.embeddingService = embeddingService;
    this.vectorStore = vectorStore;
    this.chunkSize = chunkSize;
    this.chunkOverlap = chunkOverlap;
  }

  /**
   * Ingest all .txt and .md files from a classpath directory.
   */
  public IngestResult ingestFromClasspath(String resourceDir) {
    int totalDocs = 0;
    int totalChunks = 0;

    try {
      // Read file list from a manifest resource
      List<String> files = getResourceFiles(resourceDir);

      for (String fileName : files) {
        String resourcePath = resourceDir + "/" + fileName;
        try (InputStream is = getClass().getClassLoader().getResourceAsStream(resourcePath)) {
          if (is == null) {
            log.warn("Resource not found: {}", resourcePath);
            continue;
          }
          String content = new String(is.readAllBytes(), StandardCharsets.UTF_8);
          int chunks = ingestDocument(fileName, content);
          totalChunks += chunks;
          totalDocs++;
          log.info("Ingested '{}' -> {} chunks", fileName, chunks);
        }
      }
    } catch (IOException e) {
      throw new RuntimeException("Failed to ingest from classpath: " + resourceDir, e);
    }

    return new IngestResult(totalDocs, totalChunks);
  }

  /**
   * Ingest a single document from its content string.
   */
  public int ingestDocument(String documentName, String content) {
    log.info("Ingesting document '{}' ({} chars)", documentName, content.length());

    // First, delete any existing chunks for this document (re-ingestion)
    vectorStore.deleteDocument(documentName);

    // Split into chunks
    List<String> textChunks = chunkText(content);
    log.info("Document '{}' split into {} chunks", documentName, textChunks.size());

    if (textChunks.isEmpty()) {
      log.warn("No chunks generated for document: {}", documentName);
      return 0;
    }

    // Generate embeddings
    List<float[]> embeddings = embeddingService.embedBatch(textChunks);

    // Create DocumentChunk objects with embeddings
    List<DocumentChunk> chunks = new ArrayList<>();
    for (int i = 0; i < textChunks.size(); i++) {
      chunks.add(new DocumentChunk(
          null,
          documentName,
          textChunks.get(i),
          i,
          embeddings.get(i)
      ));
    }

    // Store in vector database
    vectorStore.storeChunks(chunks);

    return chunks.size();
  }

  /**
   * Ingest documents from a filesystem directory.
   */
  public IngestResult ingestFromDirectory(Path directory) throws IOException {
    int totalDocs = 0;
    int totalChunks = 0;

    try (var files = Files.list(directory)) {
      var fileList = files
          .filter(p -> {
            String name = p.getFileName().toString().toLowerCase();
            return name.endsWith(".txt") || name.endsWith(".md");
          })
          .toList();

      for (Path file : fileList) {
        String content = Files.readString(file, StandardCharsets.UTF_8);
        String fileName = file.getFileName().toString();
        int chunks = ingestDocument(fileName, content);
        totalChunks += chunks;
        totalDocs++;
      }
    }

    return new IngestResult(totalDocs, totalChunks);
  }

  /**
   * Split text into overlapping chunks, preferring to break at sentence/paragraph boundaries.
   */
  List<String> chunkText(String text) {
    List<String> chunks = new ArrayList<>();
    if (text == null || text.isBlank()) {
      return chunks;
    }

    String cleaned = text.strip();
    int length = cleaned.length();

    if (length <= chunkSize) {
      chunks.add(cleaned);
      return chunks;
    }

    int start = 0;
    while (start < length) {
      int end = Math.min(start + chunkSize, length);

      // Try to find a good break point (paragraph or sentence boundary)
      if (end < length) {
        int breakPoint = findBreakPoint(cleaned, start, end);
        if (breakPoint > start) {
          end = breakPoint;
        }
      }

      String chunk = cleaned.substring(start, end).strip();
      if (!chunk.isEmpty()) {
        chunks.add(chunk);
      }

      // Move start forward: always advance by at least (chunkSize - chunkOverlap)
      int newStart = end - chunkOverlap;
      if (newStart <= start) {
        // Ensure forward progress
        newStart = end;
      }
      start = newStart;
    }

    return chunks;
  }

  private int findBreakPoint(String text, int start, int end) {
    int minBreak = start + chunkSize / 2;

    // Look for paragraph break
    int paragraphBreak = text.lastIndexOf("\n\n", end);
    if (paragraphBreak >= minBreak) {
      return paragraphBreak + 2;
    }

    // Look for sentence end
    for (int i = end; i > minBreak; i--) {
      char c = text.charAt(i - 1);
      if (c == '.' || c == '!' || c == '?') {
        return i;
      }
    }

    // Look for line break
    int lineBreak = text.lastIndexOf('\n', end);
    if (lineBreak >= minBreak) {
      return lineBreak + 1;
    }

    // Fall back to space
    int space = text.lastIndexOf(' ', end);
    if (space >= minBreak) {
      return space + 1;
    }

    return end;
  }

  private List<String> getResourceFiles(String resourceDir) throws IOException {
    // Read from a manifest file that lists all docs
    String manifestPath = resourceDir + "/manifest.txt";
    try (InputStream is = getClass().getClassLoader().getResourceAsStream(manifestPath)) {
      if (is == null) {
        log.warn("No manifest.txt found at {}. Returning empty list.", manifestPath);
        return List.of();
      }
      String content = new String(is.readAllBytes(), StandardCharsets.UTF_8);
      return content.lines()
          .map(String::strip)
          .filter(line -> !line.isEmpty() && !line.startsWith("#"))
          .toList();
    }
  }

  public record IngestResult(int documentsProcessed, int chunksCreated) {}
}
