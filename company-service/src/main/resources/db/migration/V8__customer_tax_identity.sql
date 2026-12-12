-- Eski yozuvlar o'z holida qoladi. Yangi kompaniya mijozlari uchun STIR servisda tekshiriladi.
ALTER TABLE customer ADD COLUMN IF NOT EXISTS customer_type VARCHAR(16);
ALTER TABLE customer ADD COLUMN IF NOT EXISTS stir VARCHAR(32);
ALTER TABLE customer DROP CONSTRAINT IF EXISTS ck_customer_type;
ALTER TABLE customer ADD CONSTRAINT ck_customer_type CHECK (customer_type IS NULL OR customer_type IN ('INDIVIDUAL', 'COMPANY'));
ALTER TABLE customer DROP CONSTRAINT IF EXISTS ck_customer_company_stir;
ALTER TABLE customer ADD CONSTRAINT ck_customer_company_stir CHECK (customer_type IS DISTINCT FROM 'COMPANY' OR (stir IS NOT NULL AND LENGTH(TRIM(stir)) > 0));
