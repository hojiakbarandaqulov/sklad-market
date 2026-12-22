# Seller lookup

Only the AI service, web and mobile AI branches are involved. Existing order, payment, inventory and publishing APIs retain their contracts. No new AI model or paid request is required to start.

## Staging

1. Build the AI service with Java 21. Allow Flyway to apply V16 to the **AI database**. Keep the existing gateway and seller login. V16 stores only public code relationships and retry times.
2. Allow outbound HTTPS to tasnif.soliq.uz and tasnif-adapter.icppa.uz for public catalog queries. Check usage terms and rate limits before a public launch. These are public website integrations and can change. The local reference still works if they are unavailable.
3. Orginfo is optional. When a contract is available, configure a **sandbox** key as `ORGINFO_API_KEY` in the AI service's secret manager. Leave it unset to avoid API requests. Never put it in a client build or share it in chat. The dedicated company search uses one request per click when enabled. [Live access](https://orginfo.uz/ru/developers/) incurs charges. [Soliq company verification](https://my.soliq.uz/remotes-services/business-without-risk/info?interactiveId=710) opens in the browser and may require a CAPTCHA.
4. Build the clients after the AI service is available. Set `VITE_SELLER_LOOKUP=false` for web or `EXPO_PUBLIC_SELLER_LOOKUP=false` for mobile at build time to hide both controls. Existing saved attributes remain intact.

## Requests

All routes use POST below `/api/v1/ai/seller` with the signed-in seller's token. They use the existing response envelope and accept RU, UZ or EN. Source product names may be in Russian or Uzbek.

- `/classify` accepts `{"query":"Бумага форматная белая"}`. Search is local by default. An explicit `"external":true` searches the [Soliq product catalog](https://tasnif.soliq.uz/) for full 17-digit MXIK options. Only the query and language go to Soliq.
- `/classify/related` accepts `{"field":"enkt","code":"17.12.14.109-00001"}`. Related suggestions are cached for one day. A temporary ICPPA outage returns pending and retries after 1, 5 and 30 minutes. Resubmitting with `"retry":true` restarts an exhausted request. Duplicate requests share a row. Refreshing the form never writes an order or stock record.
- `/companies` accepts `{"query":"example"}` or a nine-digit company tax ID as a string. When Orginfo is disabled it returns enabled=false. The UI also checks the loaded customer list and searches public Sklad Market companies by name. Confirm the company before accepting buyer details. The tax ID is for lookup only. The order API does not accept it.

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
