package com.example.rag.domain;

/**
 * Result from a vector similarity search.
 */
public record SearchResult(
    String documentName,
    String content,
    double similarity
) {}
