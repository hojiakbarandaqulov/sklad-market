-- Public code relationships only. No product names, seller IDs, credentials or order data.
CREATE TABLE ai_classifier_links (
    field VARCHAR(5) NOT NULL,
    code VARCHAR(18) NOT NULL,
    lang VARCHAR(2) NOT NULL,
    options TEXT,
    failures SMALLINT NOT NULL DEFAULT 0,
    due_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (field, code, lang)
);
CREATE INDEX ai_classifier_retry ON ai_classifier_links (due_at)
    WHERE options IS NULL AND failures < 4;
