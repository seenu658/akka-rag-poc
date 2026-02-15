-- Initialize pgvector extension
CREATE EXTENSION IF NOT EXISTS vector;

-- The application creates tables on startup, but this ensures
-- the extension is available before the app connects.
