-- Shared code suggestions by product description. The id is a digest, so seller text is not stored.
CREATE TABLE ai_classifier_search (
    id CHAR(64) PRIMARY KEY,
    options TEXT NOT NULL,
    expires_at TIMESTAMPTZ NOT NULL DEFAULT now() + interval '30 days'
);
CREATE INDEX ai_classifier_search_expiry ON ai_classifier_search (expires_at);
