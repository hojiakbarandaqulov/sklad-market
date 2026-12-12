-- V8 checksum'i o'zgarmaydi. Xaridor turini tanlash va turga bog'liq STIR cheklovi bekor qilinadi.
-- Eski customer_type qiymatlari tarix uchun qoladi. Dastur bu ustunni ishlatmaydi.
ALTER TABLE customer DROP CONSTRAINT IF EXISTS ck_customer_company_stir;
ALTER TABLE customer DROP CONSTRAINT IF EXISTS ck_customer_type;
