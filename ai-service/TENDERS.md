# Seller tenders

## Staging

1. Deploy the AI service with Flyway V17 on its own PostgreSQL database. Existing gateway routing for `/api/v1/ai/**` is enough. Set `AI_TENDERS_ENABLED=true` on the AI service before releasing the menus. Collection defaults to off.
2. Allow outbound HTTPS to `apietender.uzex.uz`. The collector reads both public TradeList types and GetTrade details. No UZEX account or paid model is used. Check the operator's automated access terms and limits before production.
3. Log in with a test seller who owns a company with active, available stock. Open Tenders on web and mobile. Check the pending count as the initial detail queue drains. Compare one item, starting price, Tashkent deadline and link with UZEX. Open a match and check that its badge clears on both devices. Save it and sign in as a different seller to check isolation.
4. Keep SMS settings empty until an approved internal relay is available. Use a test relay first. No SMS account or external provider is bundled.

## Data and scope

- The worker scans both feeds about every five minutes. Each scan checks unique IDs, row numbers and totals. Empty or incomplete scans retain the previous data and leave the last success time unchanged. A warning appears after 15 minutes. New lots enter matching after their detail request succeeds. The initial scan can take several minutes. A changed or closed listing can take time to disappear.
- Each authorized query resolves the caller's company with their JWT. The service reads available stock with the same token on feed refresh, or every ten minutes during badge polling. The token is never stored. The private projection contains product ID, name, category label and well-formed classifier codes. Background matching stops 24 hours after the last stock sync. Cleanup runs every 30 minutes. Read and saved markers expire with the lot seven days after closing. Profiles expire after 90 inactive days.
- Local TF-IDF compares terms from UZEX lines with stock names, a small Uzbek/Russian/English vocabulary, categories, sizes and exact same-system codes. This is a shortlist for seller review. Format checks cannot certify manually entered codes. The observed feed provides ENKT codes. No cross-system code equivalence is assumed. The sampled API has no dedicated image field. Files and private contact data are excluded.
- No automatic bidding. The seller applies at `https://etender.uzex.uz/lot/{id}`. This integration currently covers UZEX eTender tenders and competitive selections only.

## API

Search supports `GET /api/v1/ai/seller/tenders?q=armatura&scope=all`.
`scope=matched` (default) searches stock matches. `scope=all` searches all active, detailed
UZEX lots collected by this service, independently of available stock. A seller-owned company
is still required. Search includes lot title, lines, codes, buyer, region and number; Latin/Cyrillic
names and common word endings are normalized. `q` is limited to 160 characters.
No new migration is needed. Nonmatched lots in the all view are read-only; saving/view markers
continue to apply to the seller's matched lots. This is not a live search across other tender platforms.

All requests require a seller token. The prefix is `/api/v1/ai/seller/tenders`. Responses use the existing ApiResponse wrapper.

| Method | Suffix | Effect |
| --- | --- | --- |
| GET | empty | Refresh stock and return active matches, source freshness, pending detail count and SMS status |
| GET | /unread | Count distinct unseen, active matches |
| PUT | /{id} | Send `{}` to mark viewed or `{"saved":true}` to mark viewed and save. Use false to remove from saved |
| PUT | /sms?enabled=true | Change this seller's consent. Use false to stop delivery |

## SMS relay contract

Set `AI_TENDERS_SMS_URL` to an approved internal HTTPS endpoint and inject `AI_TENDERS_SMS_TOKEN` from the server secret store. Do not include the token in app builds, chat or logs. The opt-in control appears when configured. The service posts JSON with Bearer authorization and a stable `Idempotency-Key` for each seller, company and lot.

```json
{"event":"UZEX_TENDER_MATCH","subject":"test-seller","companyId":42,"lotId":123,"url":"https://etender.uzex.uz/lot/123"}
```

The relay must resolve the verified phone, recheck current seller ownership and consent, enforce spending limits and deduplicate by key before sending. Return 2xx after accepting the event, including on duplicate delivery. Other responses are retried up to four total attempts at five-minute intervals. The service queues only newly inserted strong matches after opt-in. A viewed item is removed from the queue. The app badge includes weaker matches too.

Run `./gradlew test bootJar` with Java 21. Docker enables the PostgreSQL integration checks. Set `UZEX_LIVE_TEST=true` for optional read-only public feed checks. Tests use a mock SMS sender.

## In-app notification release

For this release the seller requested in-app notifications only. Leave the SMS relay settings
empty: `smsAvailable=false` hides the opt-in control, and the collector does not start SMS delivery.
The existing `/unread` API supports the desktop/mobile menu badge. Poll it every 30 seconds
while visible and refresh after a successfully viewed/saved item. Refresh the list about every minute.

The feed contains seller matches only. Frontend filters should describe matching, unread and saved
items rather than promising all UZEX lots. Timestamps are epoch milliseconds and should display
in Asia/Tashkent with the closing time, not just the date.

Action behavior: `PUT /{id}` returns 404 for an absent, closed, expired or inaccessible match.
It never reports successful viewing of such a lot. Nonpositive ids and invalid action bodies
return 400. When collection is disabled, the feed returns 503 and the unread count remains zero.
The upstream `Product_Code` is treated as ENKT; its format never infers a different classifier.

Matching compares word stems, so "насосы центробежные" finds "насос центробежный". A different code
of the same product class does not block a name match; a code of another class does. A short name
contained in the other ("Задвижка" / "Задвижка стальная") is a weaker match, except for services
such as repair or rent. Stock rows whose catalog card was deleted are skipped.

Regression coverage includes seller isolation, closed-lot actions, disabled collection, malformed
SMS settings and classifier provenance. Real PostgreSQL coverage runs via
`BusinessPersistenceMigrationTest` when Docker is available. No new tender migration or URL is
required for these fixes; V17 must already have been applied.
