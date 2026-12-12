-- Eski yozuvlar o'z holida qoladi. Yangi kompaniya mijozlari uchun STIR servisda tekshiriladi.
ALTER TABLE customer ADD COLUMN customer_type VARCHAR(16);
ALTER TABLE customer ADD COLUMN stir VARCHAR(32);
ALTER TABLE customer ADD CONSTRAINT ck_customer_type CHECK (customer_type IS NULL OR customer_type IN ('INDIVIDUAL', 'COMPANY'));
ALTER TABLE customer ADD CONSTRAINT ck_customer_company_stir CHECK (customer_type IS DISTINCT FROM 'COMPANY' OR (stir IS NOT NULL AND LENGTH(TRIM(stir)) > 0));
