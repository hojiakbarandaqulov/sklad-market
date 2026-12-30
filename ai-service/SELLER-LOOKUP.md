# Seller lookup

Only the AI service, web and mobile AI branches are involved. Existing order, payment, inventory and publishing APIs retain their contracts. No new AI model or paid request is required to start.

## Staging

1. Build the AI service with Java 21. Allow Flyway to apply V16 and V18 to the **AI database**. Keep the existing gateway and seller login. V16 stores only public code relationships and retry times. V18 caches online classifier answers for 30 days under a hash of the product name, never the name itself.
2. Allow outbound HTTPS to tasnif.soliq.uz, tasnif-adapter.icppa.uz and orginfo.uz for public queries. Check usage terms and rate limits before a public launch. These are public website integrations and can change. The local reference still works if they are unavailable.
3. Company suggestions read Orginfo's public organisation search page while the seller types. This needs no key, but it is not a contracted service: the page can change and it limits requests per server address (HTTP 429). After a 429 the service leaves the site alone for a minute. Answers are cached for six hours. Set `AI_ORGINFO_PUBLIC_SEARCH=false` to turn it off. For a dependable source, sign an API contract and configure `ORGINFO_API_KEY` in the AI service's secret manager (start with a **sandbox** key). The paid API is then used only for one exact tax ID, with the public page as fallback. Never put the key in a client build or share it in chat. [Live access](https://orginfo.uz/ru/developers/) incurs charges. [Soliq company verification](https://my.soliq.uz/remotes-services/business-without-risk/info?interactiveId=710) opens in the browser and may require a CAPTCHA.
4. Build the clients after the AI service is available. Set `VITE_SELLER_LOOKUP=false` for web or `EXPO_PUBLIC_SELLER_LOOKUP=false` for mobile at build time to hide both controls. Existing saved attributes remain intact.

## Requests

All routes use POST below `/api/v1/ai/seller` with the signed-in seller's token. They use the existing response envelope and accept RU, UZ or EN. Source product names may be in Russian or Uzbek.

- `/classify` accepts `{"query":"Бумага форматная белая"}`. Search is local by default. An explicit `"external":true` asks [ICPPA](https://tasnif-adapter.icppa.uz/) to rank ENKT, TN VED, SKP and MXIK for the description, and expands each MXIK group to full 17-digit codes in the [Soliq product catalog](https://tasnif.soliq.uz/). Options come best first. Only the query and language leave the service. If ICPPA is down, Soliq alone is searched by name.
- `/classify/names` accepts `{"query":"крес"}` (3 letters or more, the last word may be unfinished) and returns up to eight product names with their ENKT or SKP code from the bundled reference. Latin and Cyrillic spellings are folded into one ("kreslo" finds "Кресло офисное", "ғишт" finds "g‘isht"). With `Accept-Language: uz`, Uzbek names from the bundled SKP/MXIK crosswalk are merged with cached official Uzbek Latin ENKT names from ICPPA's public registry (fail-open to the local reference if ICPPA is unavailable or rate-limited), falling back to Russian ENKT entries only when fewer than eight Uzbek matches exist. The clients show this list under the product name, after the seller's own matching products.
- `/classify/related` accepts `{"field":"enkt","code":"17.12.14.109-00001"}`. Related suggestions are cached for one day. A temporary ICPPA outage returns pending and retries after 1, 5 and 30 minutes. Resubmitting with `"retry":true` restarts an exhausted request. Duplicate requests share a row. Refreshing the form never writes an order or stock record.
- `/companies` accepts `{"query":"example"}` or a nine-digit company tax ID as a string. When both Orginfo sources are off it returns enabled=false. The UI also checks the loaded customer list and searches public Sklad Market companies by name. Confirm the company before accepting buyer details. The tax ID is for lookup only. The order API does not accept it.

The clients call these routes while the seller types. The best option fills every code field the seller has not touched and a category is chosen from the ENKT/SKP prefix (`categoryRules.js`, by category slug). A rename replaces only automatic values. Picking a name from the list (or typing it in full) fixes its code, and the other codes then follow the official links from that code. Picking one of the seller's own products also copies its category, unit, phone and description. An Uzbek catalogue name is sent to the online classifier as its official Russian twin, which finds far more codes; the answer is still in Uzbek. MXIK codes that name one producer or model are listed (up to 200 for the closest group) and can be searched by producer or brand, but are never filled in. A general MXIK code is filled in only from the closest group: the general code of the next group is another product. Editing a saved product never fills anything automatically.

## Data and verification

The compressed reference combines the supplied 2026-01-27 ENKT spreadsheet with the [statistics agency's bilingual crosswalk](https://stat.uz/img/news/mkhik-mst_p75063.xlsx). Its 11-digit MXIK prefixes are used to find SKP suggestions, never to create an invoice code. To refresh, download the current crosswalk and run from ai-service

```
uv run --with xlrd --with openpyxl tools/classifier_snapshot.py path/to/enkt.xls path/to/crosswalk.xlsx
```

Update the ENKT version label in ProductReference when replacing that dataset. Review the changes and rerun the paper example. [ICPPA mappings](https://tasnif-adapter.icppa.uz/ru/logic) are advisory. A saved code is a seller-supplied attribute, **not proof of official verification**. Do not feed it directly into tender alerts, invoices or customs declarations.

## Smoke tests

- Use an isolated staging seller to add the example above. Check the exact ENKT, choose a Soliq MXIK, select an SKP and enter a 10-digit customs code. Save, reopen, edit a price and publish. Check the four strings including leading zeros and the original stock, unit and prices. Try a product with no codes.
- Delay the response and change the product. Check a stale response cannot fill another item or overwrite a manual code. Test a provider outage and restart the service. The form must still save while the lookup cache retries. Saved products are never silently modified by retries.
- Check a saved customer, a public company, sandbox INN search and manual entry. Confirm phone, credit eligibility, payment and delivery are unchanged until the seller chooses a customer. Confirm guests and buyers are refused.
- Run `gradlew test bootJar` and the clients' Node tests. For optional integration tests set `CHECK_PUBLIC_CATALOGS=true` for two public example calls and `CLASSIFIER_TEST_PORT` for a disposable loopback PostgreSQL test instance. Neither needs production data.
