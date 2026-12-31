package org.example.ai.tender;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.jsoup.Jsoup;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.io.IOException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class MultiSourceTenderTest {
    private final ObjectMapper json = new ObjectMapper();
    private static final String FUTURE_ISO = Instant.now().plus(10, ChronoUnit.DAYS).truncatedTo(ChronoUnit.SECONDS).toString();
    private static final String FUTURE_LOCAL = java.time.LocalDateTime.now().plusDays(10).withNano(0).toString();
    private static final String PAST_LOCAL = java.time.LocalDateTime.now().minusDays(2).withNano(0).toString();

    @Test
    void legacyElevenFieldLotJsonDeserializesWithUzexDefaults() throws Exception {
        String legacy = """
                {"id":42,"type":1,"number":"N-42","title":"Paper","buyer":"School","region":"Tashkent",
                 "cost":"100","currency":"UZS","deadline":2000000000000,"description":"desc",
                 "lines":[{"name":"Paper","category":"","description":"","quantity":"1","codes":{"enkt":"17.12.14.109-00001"}}]}
                """;
        TenderLot lot = json.readValue(legacy, TenderLot.class);
        assertThat(lot.source()).isEqualTo(TenderLot.SOURCE_UZEX_ETENDER);
        assertThat(lot.url()).isEqualTo("https://etender.uzex.uz/lot/42");
        assertThat(lot.lines().getFirst().altName()).isEmpty();
    }

    @Test
    void uzexXaridParsesPrequestAndAuctionXAndStripsClosedOrPrivateFields() throws Exception {
        var client = spy(new UzexXaridClient(json));
        doReturn(json.readTree("""
                {"Status":200,"Data":[
                  {"id":173704,"displayId":"261291370173704","endDate":"%s","startCost":24918444.0,
                   "customerName":"HARBIY QISM","address":"Samarqand viloyati, Kattaqorgon",
                   "currencyName":"Сум","categoryName":"Издательские услуги","totalCount":2},
                  {"id":173705,"displayId":"261291370173705","endDate":"%s","startCost":100.0,"totalCount":2}
                ]}
                """.formatted(FUTURE_LOCAL, PAST_LOCAL)))
                .when(client).request(contains("GetLots"), anyString());
        var prequestLots = client.scan(UzexXaridClient.KIND_PREQUEST);
        assertThat(prequestLots).hasSize(1);
        var lot = prequestLots.getFirst();
        assertThat(lot.id()).isEqualTo(UzexXaridClient.BASE_PREQUEST + 173704);
        assertThat(lot.source()).isEqualTo(TenderLot.SOURCE_UZEX_XARID);
        assertThat(lot.currency()).isEqualTo("UZS");
        assertThat(lot.region()).isEqualTo("Samarqand viloyati");
        assertThat(lot.url()).isEqualTo("https://xarid.uzex.uz/request-proposal/detail/173704");

        doReturn(json.readTree("""
                {"Status":200,"Data":{"id":173704,"statusId":2,"endDate":"%s","startCost":24918444.0,
                 "customerName":"HARBIY QISM","currencyName":"Сум","categoryName":"Услуги",
                 "details":[{"productCode":"58.14.19.000-00001","productName":"Подписка","quantity":12}]}}
                """.formatted(FUTURE_LOCAL)))
                .when(client).request(contains("GetLot?id=173704"), isNull());
        TenderLot detailed = client.details(UzexXaridClient.KIND_PREQUEST, lot);
        assertThat(detailed).isNotNull();
        assertThat(detailed.title()).isEqualTo("Подписка");
        assertThat(detailed.lines().getFirst().codes()).containsEntry("enkt", "58.14.19.000-00001");

        doReturn(json.readTree("""
                {"Status":200,"Data":[{"id":1808,"displayNo":"26111131001808","endDate":"%s",
                 "startCost":10500000.0,"regionName":"Сурхандарья","districtName":"Байсун","totalCount":1}]}
                """.formatted(FUTURE_LOCAL)))
                .when(client).request(contains("GetList"), anyString());
        var axLots = client.scan(UzexXaridClient.KIND_AUCTIONX);
        assertThat(axLots).hasSize(1);
        assertThat(axLots.getFirst().url()).isEqualTo("https://xarid.uzex.uz/new-auction/detail/1808");

        doReturn(json.readTree("""
                {"Status":200,"Data":{"id":1808,"statusId":5,"endDate":"%s","startCost":10500000.0,
                 "customerName":"Suv xizmati","phone":"997977207","email":"a@b.uz","description":"Цемент",
                 "details":[{"productCode":"23.51.12.112-00001","productName":"Портландцемент","quantity":10.0}]}}
                """.formatted(FUTURE_LOCAL)))
                .when(client).request(contains("Get?id=1808"), isNull());
        TenderLot axDet = client.details(UzexXaridClient.KIND_AUCTIONX, axLots.getFirst());
        assertThat(axDet).isNotNull();
        assertThat(axDet.lines().getFirst().codes()).containsEntry("enkt", "23.51.12.112-00001");
        assertThat(json.writeValueAsString(axDet)).doesNotContain("997977207").doesNotContain("a@b.uz");
    }

    @Test
    void xtXaridNormalizesEnktBilingualLinesAndSurvivesPartialRegistryFailure() throws Exception {
        var client = spy(new XtXaridClient(json));
        doReturn(json.readTree("""
                {"result":[
                  {"id":10234017,"status":"publicated","start_price":65490000.0,"remain_time":341000,
                   "close_at":"%s","name":"ПГЗ из Агенства №524639","currency":"UZS",
                   "meta":{"company_name":"АО Геология",
                     "area_path":[{"path":"area.33","name":"Республика Узбекистан"},
                                  {"path":"area.33.2152","name":"Ташкентская область"}],
                     "good_maps":[{"id":"20.30.11.120_00001","name":"Краска акриловая",
                       "translate_name":{"uz-UZ@latin":"Akril bo‘yoq","ru-RU":"Краска акриловая"},
                       "amount":50,"unit":"кг","category":{"title":"Краски акриловые"}}]}},
                  {"id":10234018,"status":"close","remain_time":-10,"close_at":"%s"}
                ]}
                """.formatted(FUTURE_ISO, PAST_LOCAL)))
                .when(client).rpc(eq("ref_reduction_object_public"), anyInt(), eq(0));
        doThrow(new IOException("temporary")).when(client).rpc(eq("ref_tender_public"), anyInt(), anyInt());
        for (String other : List.of("ref_selection_public", "ref_request_proposals_public", "ref_comm_request_proposals_public")) {
            doReturn(json.readTree("{\"result\":[]}")).when(client).rpc(eq(other), anyInt(), anyInt());
        }

        List<TenderLot> lots = client.scan(XtXaridClient.KIND);
        assertThat(lots).hasSize(1);
        TenderLot lot = lots.getFirst();
        assertThat(lot.id()).isEqualTo(XtXaridClient.BASE_ID + 10234017);
        assertThat(lot.source()).isEqualTo(TenderLot.SOURCE_XT_XARID);
        assertThat(lot.title()).isEqualTo("Краска акриловая");
        assertThat(lot.buyer()).isEqualTo("АО Геология");
        assertThat(lot.region()).isEqualTo("Ташкентская область");
        assertThat(lot.url()).isEqualTo("https://xt-xarid.uz/procedure/10234017/core");
        assertThat(lot.lines().getFirst().codes()).containsEntry("enkt", "20.30.11.120-00001");
        assertThat(lot.lines().getFirst().altName()).isEqualTo("Akril bo‘yoq");

        // Bilingual altName matches both Uzbek and Russian warehouse stock with full strength.
        var matcher = new TenderMatcher(lots);
        var hits = matcher.match(List.of(
                new TenderMatcher.Product(1, "Akril bo‘yoq", "", Map.of()),
                new TenderMatcher.Product(2, "Краска акриловая", "", Map.of())));
        assertThat(hits.get(lot.id())).hasSize(2);
        assertThat(hits.get(lot.id())).allMatch(h -> h.score() >= 90);
        assertThat(TenderSearch.matches(new TenderService.Card(lot, List.of(), true, false),
                TenderSearch.normalize("akril boyoq").split("\\s+"))).isTrue();
    }

    @Test
    void cooperationParsesAuctionsEshopAndCatalogTnved() throws Exception {
        var client = spy(new CooperationClient(json));
        doReturn(json.readTree("""
                {"code":200,"data":[{"id":1420,"lotNumber":"AL1001460","name":{"uz":"Web kamera","ru":"Веб-камера"},
                 "companyName":{"uz":"Filial"},"region":{"uz":"Farg'ona"},"startPrice":466000,"endDate":"%s"}],
                 "pagination":{"hasNext":false}}
                """.formatted(FUTURE_LOCAL))).when(client).get(contains("auction/public/lots?"));
        for (String empty : List.of("local-auction/public/lots?", "tender/public?", "selection/public?")) {
            doReturn(json.readTree("{\"code\":200,\"data\":[],\"pagination\":{\"hasNext\":false}}"))
                    .when(client).get(contains(empty));
        }
        var procLots = client.scan(CooperationClient.KIND_PROCEDURES);
        assertThat(procLots).hasSize(1);
        assertThat(procLots.getFirst().url()).isEqualTo("https://new.cooperation.uz/auction/1420");

        doReturn(json.readTree("""
                {"code":200,"data":{"id":1420,"lotStatus":6,"endDate":"%s",
                 "generalInformation":{"startingPrice":466000},
                 "lotProducts":[{"code":"26.30.30.000-00006","name":{"uz":"Web-kamera","ru":"Веб-камера"},"quantity":2}]}}
                """.formatted(FUTURE_LOCAL))).when(client).get(contains("auction/public/lots/1420"));
        TenderLot det = client.details(CooperationClient.KIND_PROCEDURES, procLots.getFirst());
        assertThat(det).isNotNull();
        assertThat(det.lines().getFirst().codes()).containsEntry("enkt", "26.30.30.000-00006");
        assertThat(det.lines().getFirst().altName()).isEqualTo("Web-kamera");

        doReturn(json.readTree("""
                {"code":200,"data":[{"id":28038,"lotNumber":"ML1028043",
                 "productName":{"uz":"Yog‘och to‘siqlar","ru":"Шпалы деревянные"},
                 "enktCode":"16.10.32.123-00001","quantity":49,"measure":{"uz":"dona"},"endDate":"%s"}],
                 "pagination":{"hasNext":false}}
                """.formatted(FUTURE_LOCAL))).when(client).get(contains("eshop/lots/active"));
        doReturn(json.readTree("{\"code\":200,\"data\":[],\"pagination\":{\"hasNext\":false}}"))
                .when(client).get(contains("local-shop/lots/active"));
        doReturn(json.readTree("""
                {"statusCode":200,"result":{"count":1,"result":[
                  {"statusId":6,"endDate":"%s","lotTnved":"8545200000","lotEnkt":null,
                   "measureName":"штук","productName":"Электр машиналар щеткалари","lotNumber":"SL1648868","quantity":900}
                ]}}
                """.formatted(FUTURE_LOCAL))).when(client).get(contains("GetLotsInTrade"));

        var shopLots = client.scan(CooperationClient.KIND_SHOP_TRADES);
        assertThat(shopLots).hasSize(2);
        var tnvedLot = shopLots.stream().filter(l -> l.number().equals("SL1648868")).findFirst().orElseThrow();
        assertThat(tnvedLot.lines().getFirst().codes()).containsEntry("tnved", "8545200000");
        assertThat(tnvedLot.url()).isEqualTo("https://new.cooperation.uz/active-trades?tab=eCatalog");

        // Exact TNVED match from Cooperation works in TenderMatcher.
        var hits = new TenderMatcher(shopLots).match(List.of(
                new TenderMatcher.Product(9, "Щётки угольные", "", Map.of("tnved", "8545200000"))));
        assertThat(hits).containsKey(tnvedLot.id());
        assertThat(hits.get(tnvedLot.id()).getFirst().reason()).isEqualTo("tnved");
    }

    @Test
    void internationalClientParsesWorldBankAndEbrdAndSkipsAwardsOrClosed() throws Exception {
        var client = spy(new InternationalTenderClient(json));
        doReturn(json.readTree("""
                {"procnotices":[
                  {"id":"OP00486023","notice_type":"Invitation for Bids","notice_status":"Published",
                   "submission_deadline_date":"%s","project_name":"Uzbekistan Gas Facility",
                   "bid_reference_no":"GLRF/26/02","bid_description":"Supply of shut-off valves",
                   "contact_organization":"Uztransgaz","contact_email":"secret@uz.uz"},
                  {"id":"OP00486024","notice_type":"Contract Award","notice_status":"Published",
                   "submission_deadline_date":"%s","bid_description":"Already awarded"}
                ]}
                """.formatted(FUTURE_ISO, FUTURE_ISO))).when(client).fetchWorldBank();
        String ebrdFuture = java.time.LocalDateTime.now().plusDays(15)
                .format(java.time.format.DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm"));
        doReturn(Jsoup.parse("""
                <table>
                  <tr><td><a href="viewNotice.html?displayNoticeId=46947718">Uzbekistan: Pump stations</a></td>
                      <td>Invitation For Tenders</td><td>Pump stations</td><td>13/11/2026 04:28</td>
                      <td>%s UK Time</td><td>Open</td>
                      <td>[Namangan Water, 49359, Uzbekistan, NWP, 1, Works, Single, JSC Uzsuvtaminot]</td></tr>
                  <tr><td><a href="viewNotice.html?displayNoticeId=46947719">Uzbekistan: Old</a></td>
                      <td>IFT</td><td>Old</td><td>13/11/2026 04:28</td><td>%s UK Time</td><td>Closed</td><td>Uzbekistan</td></tr>
                </table>
                """.formatted(ebrdFuture, ebrdFuture))).when(client).fetchEbrd();

        var lots = client.scan(InternationalTenderClient.KIND);
        assertThat(lots).hasSize(2);
        var wb = lots.stream().filter(l -> l.source().equals(TenderLot.SOURCE_WORLDBANK)).findFirst().orElseThrow();
        assertThat(wb.url()).isEqualTo("https://projects.worldbank.org/en/projects-operations/procurement-detail/OP00486023");
        assertThat(json.writeValueAsString(wb)).doesNotContain("secret@uz.uz");
        var ebrd = lots.stream().filter(l -> l.source().equals(TenderLot.SOURCE_EBRD)).findFirst().orElseThrow();
        assertThat(ebrd.buyer()).isEqualTo("JSC Uzsuvtaminot");
        assertThat(ebrd.url()).isEqualTo("https://ecepp.ebrd.com/delta/viewNotice.html?displayNoticeId=46947718");
    }

    @Test
    void collectorIsolatesFailingSourceAndDrainsHealthySources() throws Exception {
        TenderSource failing = mock(TenderSource.class);
        when(failing.kinds()).thenReturn(List.of(1));
        when(failing.scan(1)).thenThrow(new IOException("down"));

        TenderSource healthy = mock(TenderSource.class);
        when(healthy.kinds()).thenReturn(List.of(5));
        when(healthy.completeOnScan(5)).thenReturn(true);
        when(healthy.refreshMinutes(5)).thenReturn(5);
        var lot = new TenderLot(500_000_000_001L, 5, "1", "Cement", "Buyer", "Tashkent", "100", "UZS",
                System.currentTimeMillis() + 3600_000, "", List.of(), TenderLot.SOURCE_XT_XARID,
                "https://xt-xarid.uz/procedure/1/core");
        when(healthy.scan(5)).thenReturn(List.of(lot));

        TenderStore store = mock(TenderStore.class);
        when(store.claim(1)).thenReturn(true);
        when(store.claim(5)).thenReturn(true);
        when(store.nextPending(anySet())).thenReturn(Optional.empty());
        TenderInventory inv = mock(TenderInventory.class);
        TenderSms sms = mock(TenderSms.class);

        var collector = new TenderCollector(List.of(failing, healthy), store, inv, sms, true);
        collector.collect();
        verify(store).replace(5, List.of(lot), true, 5);
        verify(store, never()).replace(eq(1), anyList(), anyBoolean(), anyInt());
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "MULTI_SOURCE_LIVE_TEST", matches = "true")
    void liveProbeAllSources() throws Exception {
        long maxSafeJs = 9_007_199_254_740_991L;
        List<TenderSource> sources = List.of(
                new UzexClient(json),
                new UzexXaridClient(json),
                new XtXaridClient(json),
                new CooperationClient(json),
                new InternationalTenderClient(json));
        int total = 0;
        for (TenderSource src : sources) {
            for (int kind : src.kinds()) {
                List<TenderLot> lots = src.scan(kind);
                total += lots.size();
                System.out.printf("LIVE kind=%d (%s): %d lots%n", kind, src.getClass().getSimpleName(), lots.size());
                for (TenderLot l : lots) {
                    assertThat(l.id()).isPositive().isLessThanOrEqualTo(maxSafeJs);
                    assertThat(l.title()).isNotBlank();
                    assertThat(l.url()).startsWith("https://");
                }
                if (!src.completeOnScan(kind) && !lots.isEmpty()) {
                    TenderLot det = src.details(kind, lots.getFirst());
                    System.out.printf("   sampled detail kind=%d -> %s (lines=%d)%n",
                            kind, det == null ? "closed" : det.title(), det == null ? 0 : det.lines().size());
                }
            }
        }
        System.out.println("LIVE TOTAL ACTIVE LOTS ACROSS ALL SOURCES: " + total);
        assertThat(total).isGreaterThan(300);
    }
}
