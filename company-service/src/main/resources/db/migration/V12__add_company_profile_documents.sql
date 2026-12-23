CREATE TABLE company_profile_document (
    id BIGSERIAL PRIMARY KEY,
    company_id BIGINT NOT NULL REFERENCES company(id),
    title VARCHAR(200) NOT NULL,
    document_type VARCHAR(20) NOT NULL CHECK (document_type IN ('DOCUMENT', 'CERTIFICATE')),
    attach_id VARCHAR(255) NOT NULL,
    file_name VARCHAR(255) NOT NULL,
    content_type VARCHAR(100) NOT NULL,
    size_bytes BIGINT NOT NULL CHECK (size_bytes > 0 AND size_bytes <= 2097152),
    created_date TIMESTAMP,
    modified_date TIMESTAMP,
    created_by BIGINT,
    modified_by BIGINT,
    deleted BOOLEAN NOT NULL DEFAULT FALSE
);

CREATE INDEX idx_company_profile_document_active
    ON company_profile_document(company_id, created_date DESC, id DESC) WHERE deleted = FALSE;
