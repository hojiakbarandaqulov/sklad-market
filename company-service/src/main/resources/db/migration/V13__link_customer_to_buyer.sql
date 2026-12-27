ALTER TABLE customer ADD COLUMN buyer_id BIGINT;
CREATE INDEX idx_customer_buyer ON customer (buyer_id);
