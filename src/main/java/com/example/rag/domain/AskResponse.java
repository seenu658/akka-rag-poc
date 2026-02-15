package com.example.rag.domain;

import java.util.List;

/**
 * Response payload containing the LLM answer and source documents.
 */
public record AskResponse(
    String answer,
    List<SourceDocument> sources
) {
  public record SourceDocument(
      String documentName,
      double relevanceScore
  ) {}
}
