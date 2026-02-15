package com.example.rag.domain;

/**
 * Response after document ingestion.
 */
public record IngestResponse(
    int documentsProcessed,
    int chunksCreated,
    String message
) {}
