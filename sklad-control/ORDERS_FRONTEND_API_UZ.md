# Sklad Control — so‘rovlar va buyurtmalar API

So‘rovlarni va buyurtmalarni ilovaning API Gateway manziliga yuboring. Misollardagi ID va qiymatlar namuna.

- `Authorization: Bearer <access_token>`
- `Accept-Language: UZ` (`RU` va `EN` ham ishlaydi)
- JSON tanali so‘rovlarda `Content-Type: application/json`
- Muvaffaqiyatli JSON javobi odatda `{"success":true,"data":...}` formatida.

## Ekranlar va tugmalar

| Ekran yoki amal | API | Rol |
|---|---|---|
| Xaridorning «Yuborilgan so‘rovlar» ro‘yxati | `GET /api/v1/leads` | BUYER yoki SELLER o‘z yuborgan so‘rovlari uchun |
| Sotuvchining «Kelgan so‘rovlar» ro‘yxati | `GET /api/v1/leads/seller?companyId=7` | SELLER |
| So‘rovni ochish | `GET /api/v1/leads/{leadId}` | So‘rovdagi xaridor yoki sotuvchi |
| Mahsulotdan so‘rov yuborish | `POST /api/v1/leads` | BUYER |
| Savatdan so‘rov yuborish | `POST /api/v1/cart/checkout-rfq` | BUYER yoki SELLER |
| So‘rov miqdorini o‘zgartirish | `PATCH /api/v1/leads/{leadId}/items` | So‘rov egasi BUYER |
| So‘rovni ko‘rilgan deb belgilash yoki yopish | `PUT /api/v1/leads/{leadId}/status` | So‘rovdagi sotuvchi |
| Qabul qilish va zaxiralash | `POST /api/v1/leads/{leadId}/accept` | So‘rovdagi sotuvchi |
| Qabul qilinmagan so‘rovni bekor qilish | `DELETE /api/v1/leads/cancel/{leadId}` | So‘rov egasi |
| Bevosita buyurtma yaratish | `POST /api/v1/orders` | BUYER yoki SELLER |
| Xaridor buyurtmalari tarixi | `GET /api/v1/orders` | BUYER yoki SELLER o‘z buyurtmalari uchun |
| Sotuvchining joriy buyurtmalari | `GET /api/v1/orders/seller?companyId=7&status=RESERVED` | Kompaniya egasi SELLER |
| Buyurtmani ochish | `GET /api/v1/orders/{orderId}` | Buyurtmadagi xaridor yoki kompaniya egasi |
| Sotuv oynasini ochish | `GET /api/v1/orders/{orderId}/checkout` | Kompaniya egasi SELLER |
| Sotish va hisob-faktura yaratish | `POST /api/v1/orders/{orderId}/complete-sale` | Kompaniya egasi SELLER |
| Hisob-fakturani ko‘rish | `GET /api/v1/orders/{orderId}/invoice` | Buyurtmadagi xaridor yoki kompaniya egasi |
| Mavjud rezervdan jo‘natish | `POST /api/v1/orders/{orderId}/ship` | Kompaniya egasi SELLER |
| Buyurtmani bekor qilish | `POST /api/v1/orders/{orderId}/cancel` | Buyurtmadagi xaridor yoki kompaniya egasi |
| Ombor mahsulotining sotuv sozlamalari va chegirmasini tahrirlash | `PATCH /api/v1/control/products/{inventoryProductId}/sale-settings` | Kompaniya egasi SELLER |

## Raqamlar va statuslar

Ekranda **`orderNumber`**ni ko‘rsating. Masalan, so‘rov `id: 53` va undan yaratilgan buyurtma `id: 55` bo‘lsa, ikkala javobda ham `orderNumber: "RQ-53"` keladi. So‘rov API’larida 53, buyurtma API’larida 55 ishlatiladi. So‘rov javobidagi `acceptedOrderId: 55` buyurtmani ochish uchun kerak. Qabul qilishgacha bu qiymat `null` bo‘ladi. Bevosita buyurtma `ORD-55` kabi raqam oladi.

So‘rov kartasidagi yozuvni **`displayStatus`** bo‘yicha chiqaring.

| Qiymat | Ekrandagi yozuv | Qachon |
|---|---|---|
| `NEW` | Yangi | So‘rov hali qabul qilinmagan va 24 soat to‘lmagan |
| `WAITING` | Kutilmoqda | 24 soat o‘tgan va so‘rov hali qabul qilinmagan |
| `IN_PROGRESS` | Jarayonda | So‘rov qabul qilingan va buyurtma hali yakunlanmagan |
| `COMPLETED` | Yakunlangan | Bog‘langan buyurtma `SHIPPED` |
| `CANCELED` | Bekor qilingan | So‘rov yopilgan yoki bekor qilingan. Bog‘langan buyurtma bekor qilingan, rad etilgan yoki rezerv muddati tugagan bo‘lsa ham shu qiymat qaytadi |

`GET /api/v1/leads`, `GET /api/v1/leads/seller` va `GET /api/v1/leads/{leadId}` bog‘langan buyurtma holatini hisobga oladi. Buyurtma holatini vaqtincha olib bo‘lmasa, qabul qilingan so‘rov `IN_PROGRESS` sifatida chiqadi.

Ro‘yxatdagi `status` filtri saqlangan so‘rov holati bo‘yicha ishlaydi. Qiymatlari `NEW`, `VIEWED`, `CONTACTED`, `ACCEPTED`, `CLOSED`, `CANCELED`. Masalan, `status=NEW` bilan olingan eski so‘rovning `displayStatus`i `WAITING` bo‘lishi mumkin. Besh ekraniy holatni `displayStatus`dan o‘qing. Yangi so‘rovlar sonini alohida ko‘rsatish uchun `GET /api/v1/leads/seller?status=NEW&page=1&perPage=1` javobidagi `data.meta.total` ishlatiladi. Bu son barcha `NEW` so‘rovlarini, jumladan 24 soatdan oshganlarini ham qamrab oladi.

Buyurtma ro‘yxatida `status` Order API’ning o‘z qiymatidir. `RESERVED` — omborda ajratilgan, `SHIPPED` — ombordan chiqim tasdiqlangan, `CANCELLED` — bekor qilingan, `EXPIRED` — rezerv muddati tugagan, `REJECTED` — rezerv yaratilmadi. `RESERVING`, `FINALIZING`, `SHIPPING` va `CANCELLING` o‘tish jarayonlarini bildiradi. So‘rovda `CANCELED`, buyurtmada `CANCELLED` yozilishiga e’tibor bering.

## So‘rov API’lari

### Ro‘yxat va tafsilot

- Ro‘yxatda `page` standart 1, `perPage` standart 20. Ixtiyoriy `source` — `PRODUCT` yoki `CART`. Sotuvchi ro‘yxatida `companyId` ham ixtiyoriy.
- Ro‘yxatdagi yozuvlar `data.items` ichida, sahifalash `data.meta` ichida keladi. Tafsilotda `data` bitta so‘rov obyektidir.

Javobning asosiy maydonlari:

```json
{
  "success": true,
  "data": {
    "items": [
      {
        "id": 53,
        "orderNumber": "RQ-53",
        "acceptedOrderId": 55,
        "status": "ACCEPTED",
        "displayStatus": "IN_PROGRESS",
        "companyId": 7,
        "source": "CART",
        "items": [
          {"productId": 65, "productNameSnapshot": "Press", "priceSnapshot": 14000, "quantity": 50}
        ]
      }
    ],
    "meta": {"total": 1, "page": 1, "perPage": 20, "totalPages": 1}
  }
}
```

### Yaratish va tahrirlash

Mahsulot sahifasidan `POST /api/v1/leads`:

```json
{
  "source": "PRODUCT",
  "productId": 65,
  "quantity": 50,
  "contactName": "Xaridor",
  "contactPhone": "+998901234567",
  "deliveryAddress": "Toshkent",
  "comment": "Qo‘ng‘iroq qiling"
}
```

`contactName` va `contactPhone` majburiy. `contactEmail`, `deliveryAddress`, `neededDate` (`YYYY-MM-DD`) va `comment` ixtiyoriy. Miqdor mahsulotning minimal buyurtma miqdoriga mos bo‘lsin. Javob `data`da bitta so‘rov keladi.

Savatdan `POST /api/v1/cart/checkout-rfq`:

```json
{
  "cartItemIds": [301, 302],
  "contactName": "Xaridor",
  "contactPhone": "+998901234567",
  "deliveryAddress": "Toshkent"
}
```

`cartItemIds`ga savat pozitsiyasi ID’lari beriladi. Backend tanlangan pozitsiyalarni sotuvchi va kompaniya bo‘yicha ajratadi. Javob `data.createdCount` va `data.leads`ni qaytaradi.

`PATCH /api/v1/leads/53/items` tanlangan mahsulotlarning miqdorini o‘zgartiradi:

```json
{"items":[{"productId":65,"quantity":55}]}
```

So‘rov `NEW`, `VIEWED` yoki `CONTACTED` holatida bo‘lsin va buyurtmaga hali bog‘lanmagan bo‘lsin. Faqat so‘rovdagi mavjud mahsulotlar yuboriladi. Musbat miqdor va ko‘pi bilan 3 kasr xonasi qabul qilinadi. Javobda yangilangan so‘rov keladi.

`PUT /api/v1/leads/53/status` uchun misol: `{"status":"VIEWED"}`. Yopish uchun `{"status":"CLOSED","closeReason":"Mahsulot mavjud emas"}` yuborish mumkin. Qabul qilish tugmasi `/accept`ga bog‘lanadi.

`DELETE /api/v1/leads/cancel/53` body talab qilmaydi va `data: true` qaytaradi. Qabul qilingandan keyin bekor qilish buyurtma ID’si orqali bajariladi.

### Qabul qilish va zaxiralash

`POST /api/v1/leads/53/accept`:

```json
{
  "idempotencyKey": "accept-53-001",
  "buyerAgreementConfirmed": false,
  "items": [{"productId": 65, "quantity": 50}]
}
```

Barcha mahsulotlarni bir martadan yuboring. Miqdorni so‘ralganidan oshirib bo‘lmaydi. Kamaytirilgan bo‘lsa, xaridor roziligini olgandan keyin `buyerAgreementConfirmed: true` yuboring. Minimal buyurtma miqdori va mavjud qoldiq tekshiriladi.

Javobdagi `data.id` — yaratilgan buyurtma ID’si. Shu ID orqali sotuv oynasini oching. So‘rov ro‘yxatini yangilang va `acceptedOrderId` hamda `displayStatus`ni o‘qing.

## Buyurtma API’lari

### Bevosita buyurtma yaratish

`POST /api/v1/orders`:

```json
{
  "companyId": 7,
  "idempotencyKey": "order-20261113-001",
  "deliveryAddress": "Toshkent, Chilonzor",
  "longitude": 69.2145,
  "latitude": 41.2847,
  "note": "Qo‘ng‘iroq qiling",
  "items": [{"productId": 65, "quantity": 50}]
}
```

Xaridor identifikatori tokenning `profileId` maydonidan olinadi. Sotuvchi boshqa xaridor nomidan forma to‘ldiradigan bo‘lsa, bu endpoint uning xaridor ID’sini qabul qilmaydi. Koordinatalar majburiy. `deliveryAddress` va `note` ixtiyoriy. Narx backenddan olinadi. Barcha mahsulotlar bitta kompaniya va valyutaga tegishli bo‘lsin. `productId` — Market mahsuloti ID’si.

### Ro‘yxat va tafsilot

- `GET /api/v1/orders?page=1&perPage=20` — joriy foydalanuvchining xarid buyurtmalari.
- `GET /api/v1/orders/seller?companyId=7&page=1&perPage=20&status=RESERVED` — kompaniya buyurtmalari. Sotuvchi uchun `companyId` majburiy. Barcha holatlarni olish uchun `status`ni yubormang.
- Ikkala ro‘yxatda `page` 1 dan, `perPage` 1–100. Ixtiyoriy `dateFrom` va `dateTo` formatlari `YYYY-MM-DD`, chegaralar Toshkent vaqti bo‘yicha. Ro‘yxat `data.content` ichida, umumiy son `data.totalElements`da.
- `GET /api/v1/orders/55` — `data`da bitta buyurtma. Asosiy maydonlar `id`, `orderNumber`, `status`, `items`, `totalAmount`, `currency`, `deliveryAddress`, `longitude`, `latitude` va `expiresAt`.

### Sotuv oynasi va hisob-faktura

**1. Oynani ochish.** `GET /api/v1/orders/55/checkout` ni chaqiring. Shartnomali mijoz tanlansa `?customerId=12` yuborish mumkin.

| Javob maydoni | Formada ishlatilishi |
|---|---|
| `data.order` | Buyurtma, mahsulotlar, narx va manzil |
| `data.availability[]` | Har mahsulot uchun `productId`, `reservedQuantity`, `availableQuantity`, `maxSaleQuantity`. Sotuv miqdorining yuqori chegarasi uchun `maxSaleQuantity`ni ishlating |
| `data.paymentMethods` | `CASH`, `CASHLESS`, `TRANSFER`, `CREDIT` |
| `data.customer` | Tanlangan mijoz ma’lumotlari. `customerId` berilmasa `null` |

Mijoz tanlagichiga `GET /api/v1/customers?companyId=7&page=1&perPage=20` ulansa bo‘ladi. Natijalar `data.items`da, qidirish uchun `search` yuboriladi.

**2. Ixtiyoriy chek yoki hujjat yuklash.** `POST /api/v1/attach/upload` ga `multipart/form-data` bilan `file` yuboring. Javobdagi `data.id` qiymatini `attachmentId` sifatida yuboring. Sotuv API’si PDF, JPEG, PNG va WebP fayllarini 2 MiB gacha qabul qiladi.

**3. Sotuvni tasdiqlash.** `POST /api/v1/orders/55/complete-sale`:

```json
{
  "idempotencyKey": "sale-55-001",
  "paymentMethod": "CASH",
  "buyerName": "Xaridor",
  "buyerPhone": "+998901234567",
  "deliveryMethod": "DELIVERY",
  "deliveryAddress": "Toshkent, Chilonzor",
  "longitude": 69.2145,
  "latitude": 41.2847,
  "items": [{"productId": 65, "quantity": 50, "unitPrice": 14000}]
}
```

- `DELIVERY`da telefon va manzil majburiy. Koordinata yuborilsa, ikkalasini birga yuboring. Longitude −180…180, latitude −90…90 va ko‘pi bilan 7 kasr xonasi. Manzil o‘zgarmasa va koordinata yuborilmasa, oldingi koordinatalar saqlanadi. `PICKUP` tanlansa, yetkazish manzili va koordinatalar tozalanadi.
- `CREDIT` uchun `customerId`, mijozning shartnoma raqami va musbat to‘lov muddati kerak.
- Barcha mahsulotlarni bir martadan yuboring. Miqdor va narx musbat va ko‘pi bilan 3 kasr xonasiga ega bo‘lsin. Backend qoldiqni tekshiradi va jami summani hisoblaydi.
- Javobdagi `data` — hisob-faktura. Undagi `number` hisob-faktura raqami, `orderId` buyurtma ID’si, `totalAmount` jami summa. Shuningdek mahsulotlar, yetkazish va to‘lov ma’lumotlari qaytadi.

**4. Tarixda ko‘rish.** Sotuvdan keyin buyurtma va so‘rov ro‘yxatlarini yangilang. Buyurtma `SHIPPED`, bog‘langan so‘rov `displayStatus: "COMPLETED"` bo‘ladi. Hisob-fakturani keyin `GET /api/v1/orders/55/invoice` orqali olish mumkin.

`POST /api/v1/orders/55/ship` va `POST /api/v1/orders/55/cancel` body talab qilmaydi. `ship` mavjud rezervdan chiqim qiladi. Hisob-faktura kerak bo‘lgan formadagi tugmani `complete-sale`ga ulang. `cancel` joriy holatga qarab rezervni bo‘shatadi va yangilangan buyurtmani qaytaradi.

## Sotuv sozlamalari va chegirma

`PATCH /api/v1/control/products/{inventoryProductId}/sale-settings` sotuv sozlamalarini qisman yangilaydi. URL’da ombor ro‘yxatidagi mahsulotning `id`sini yuboring. JSON body’da o‘zgartirmoqchi bo‘lgan maydonlarni bering. Yuborilmagan yoki `null` bo‘lgan maydon uchun backend joriy qiymatdan foydalanadi. Kamida bitta maydon `null`dan boshqa qiymatga ega bo‘lishi kerak. Bo‘sh body uchun `400` qaytadi.

| Body maydoni | Qiymati |
|---|---|
| `wholeSale` | `true` yoki `false`. Ulgurji savdo. |
| `retail` | `true` yoki `false`. Chakana savdo. |
| `priceType` | `FIXED`, `FROM_PRICE` yoki `NEGOTIABLE`. |
| `price` | Asosiy narx. Butun qismda ko‘pi bilan 16 raqam, kasr qismida 2 raqam. `FIXED` va `FROM_PRICE` uchun musbat narx talab qilinadi. |
| `currency` | `UZS` yoki `USD`. |
| `minProduct` | Minimal buyurtma miqdori, musbat butun son. Ulgurji savdoda musbat qiymat talab qilinadi. |
| `discountPercent` | Chegirma foizi, 0–99 oralig‘idagi butun son. `0` chegirmani olib tashlaydi. |
| `showInMarket` | `true` yoki `false`. Marketda ko‘rsatish sozlamasi. Marketda ko‘rinadigan mahsulotda ulgurji yoki chakana savdodan kamida bittasi yoqilgan bo‘lishi kerak. |

Barcha maydonlar bilan yuborish namunasi.

```json
{
  "wholeSale": true,
  "retail": false,
  "priceType": "FIXED",
  "price": 14000,
  "currency": "UZS",
  "minProduct": 50,
  "discountPercent": 15,
  "showInMarket": true
}
```

Faqat chegirmani o‘zgartirish namunasi.

```json
{"discountPercent": 15}
```

Kelishiladigan narxli (`NEGOTIABLE`) mahsulotga musbat chegirma berilsa, `400` qaytadi. Omborda arxivlangan mahsulotga sozlama yuborilsa, `409` qaytadi.

Javobning narxga tegishli asosiy maydonlari:

```json
{
  "success": true,
  "data": {
    "id": 21,
    "productId": 65,
    "price": 14000,
    "currency": "UZS",
    "discountPercent": 15,
    "effectivePrice": 11900
  }
}
```

`price` — asosiy narx, `effectivePrice` — chegirmadan keyingi narx. Mahsulot kartasidagi narxni yangilash uchun javobdagi `effectivePrice`ni ishlating. `POST /api/v1/orders` hozir asosiy narxni oladi. `complete-sale` summani yuborilgan `unitPrice` asosida hisoblaydi, shuning uchun chegirma shu sotuvga qo‘llansa, formadagi yakuniy narxni `unitPrice`da yuboring.

## Xatolar va qayta urinish

- `400` — maydon yoki miqdor noto‘g‘ri. Javobdagi `message` va mavjud bo‘lsa `errors`ni ko‘rsating.
- `401` / `403` — token, rol yoki egalik bilan bog‘liq xato.
- `404` — buyurtma yoki hisob-faktura kabi resurs topilmadi.
- `409` — qoldiq yetishmaydi, holat amal bajarishga ruxsat bermaydi yoki kalit boshqa so‘rov uchun ishlatilgan.
- `503` yoki tarmoq uzilishi — aynan o‘sha amalni takrorlaganda `idempotencyKey` va payload’ni saqlang. Yangi amal uchun yangi kalit yarating. Backend urinishni yakuniy rad qilgan bo‘lsa, avval sababni bartaraf eting, keyin yangi urinish boshlang.
- Texnik tekshiruv uchun javobdagi `trace_id`ni saqlang.
