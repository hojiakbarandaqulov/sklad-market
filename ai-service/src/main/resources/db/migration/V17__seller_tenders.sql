-- UZEX assigns lot ids across both procurement types. Private state always needs both owner keys.
CREATE TABLE ai_tender_feed (
    kind integer PRIMARY KEY,
    scanned_at timestamptz,
    lease_until timestamptz,
    revision bigint NOT NULL DEFAULT 0
);
INSERT INTO ai_tender_feed(kind) VALUES (1), (2);

CREATE TABLE ai_tender_lot (
    id bigint PRIMARY KEY,
    kind integer NOT NULL REFERENCES ai_tender_feed,
    listing jsonb NOT NULL,
    detail jsonb,
    deadline timestamptz NOT NULL,
    active boolean NOT NULL DEFAULT true,
    retry_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX ai_tender_retry ON ai_tender_lot(retry_at) WHERE active;

CREATE TABLE ai_tender_profile (
    owner_sub text NOT NULL,
    company_id bigint NOT NULL,
    products jsonb NOT NULL,
    synced_at timestamptz NOT NULL DEFAULT now(),
    revision bigint NOT NULL DEFAULT -1,
    sms_since timestamptz,
    PRIMARY KEY(owner_sub, company_id)
);

CREATE TABLE ai_tender_match (
    owner_sub text NOT NULL,
    company_id bigint NOT NULL,
    lot_id bigint NOT NULL REFERENCES ai_tender_lot ON DELETE CASCADE,
    hits jsonb,
    seen boolean NOT NULL DEFAULT false,
    saved boolean NOT NULL DEFAULT false,
    sms_due timestamptz,
    attempts integer NOT NULL DEFAULT 0,
    PRIMARY KEY(owner_sub, company_id, lot_id),
    FOREIGN KEY(owner_sub, company_id) REFERENCES ai_tender_profile ON DELETE CASCADE
);
CREATE INDEX ai_tender_sms ON ai_tender_match(sms_due) WHERE sms_due IS NOT NULL;
