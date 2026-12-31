-- Register additional Uzbekistan public procurement feeds alongside UZEX eTender (kinds 1, 2).
-- Kinds:
--   1 = UZEX eTender competitive selection
--   2 = UZEX eTender tenders
--   3 = UZEX Xarid price requests (prequest)
--   4 = UZEX Xarid national reverse auction (auctionx)
--   5 = XT-Xarid / Hayot Birja (tenders, selections, reverse auctions, RFPs, commercial RFPs)
--   6 = New Cooperation auctions, local auctions, tenders and selections
--   7 = New Cooperation active e-shop, local-shop and e-catalog competitive lots
--   8 = International Uzbekistan donor tenders (World Bank, EBRD)
INSERT INTO ai_tender_feed(kind) VALUES (3), (4), (5), (6), (7), (8)
ON CONFLICT (kind) DO NOTHING;
