package org.example.ai.tender;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.example.ai.gateway.GatewayUnavailableException;
import org.example.ai.warehouse.WarehouseClient;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.io.IOException;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class TenderTest {
    private final ObjectMapper json = new ObjectMapper();

    @Test
    @EnabledIfEnvironmentVariable(named = "UZEX_LIVE_TEST", matches = "true")
    void publicListingsAndLines() throws Exception {
        var source = new UzexClient(json);
        for (int type : List.of(1, 2)) {
            var lots = source.scan(type);
            assertThat(lots).isNotEmpty();
            var lot = source.details(lots.getLast());
            assertThat(lot).isNotNull();
            assertThat(lot.title()).isNotBlank();
            System.out.printf("UZEX type %d: %d lots, sampled %d lines%n", type, lots.size(), lot.lines().size());
        }
    }

    @Test
    void parsesNestedLinesAndRejectsIncompleteScans() throws Exception {
        var source = spy(new UzexClient(json));
        String row = """
                [{"id":8,"type_id":2,"total_count":1,"rn":1,"name":"test","end_date":"2026-12-20T15:00:00"}]
                """;
        doReturn(json.readTree(row)).when(source).request(eq("TradeList"), anyString());
        var lot = source.scan(2).getFirst();
        assertThat(lot.deadline()).isEqualTo(java.time.Instant.parse("2026-12-20T10:00:00Z").toEpochMilli());
        var details = json.createObjectNode().put("id", 8).put("status_id", 4).put("end_date", "2026-12-20T15:00:00")
                .put("budget_products", """
                        [{"Product_Name":"Бумага","Product_Code":"17.12.14.109-00001","Quantity":4}]
                        """);
        doReturn(details).when(source).request("GetTrade/8/0", null);
        assertThat(source.details(lot).lines().getFirst().codes()).containsEntry("enkt", "17.12.14.109-00001");
        details.put("status_id", 5);
        assertThat(source.details(lot)).isNull();
        doReturn(json.readTree(row.replace("count\":1", "count\":2"))).when(source).request(eq("TradeList"), anyString());
        assertThatThrownBy(() -> source.scan(2)).isInstanceOf(IOException.class);
    }

    @Test
    void privateProjectionChecksCardIdentityAndStock() throws Exception {
        var warehouse = mock(WarehouseClient.class);
        var inventory = new TenderInventory(warehouse, null);
        JsonNode row = json.readTree("""
                {"id":101,"productId":42,"catalogCardAvailable":true,"availableQuantity":1,
                "product":{"id":42,"companyId":5,"name":"Paper","phone":"private","attributes":{"mxik":"123"}}}
                """);
        when(warehouse.availableInventory(1,5,null)).thenReturn(new WarehouseClient.Page(List.of(row), 1));
        assertThat(inventory.snapshot(null, 5)).containsExactly(new TenderMatcher.Product(42,"Paper","",Map.of()));
        JsonNode deleted = json.readTree("""
                {"id":102,"productId":43,"catalogCardAvailable":false,"availableQuantity":3,"product":null}
                """);
        when(warehouse.availableInventory(1,5,null)).thenReturn(new WarehouseClient.Page(List.of(deleted, row), 2));
        assertThat(inventory.snapshot(null, 5)).hasSize(1);
        when(warehouse.availableInventory(1,6,null)).thenReturn(new WarehouseClient.Page(List.of(row), 1));
        assertThatThrownBy(() -> inventory.snapshot(null, 6)).isInstanceOf(GatewayUnavailableException.class);
        when(warehouse.availableInventory(1,5,null)).thenReturn(new WarehouseClient.Page(List.of(row), 2));
        assertThatThrownBy(() -> inventory.snapshot(null, 5)).isInstanceOf(GatewayUnavailableException.class);
    }

    @Test
    void upstreamProductCodeCannotBeGuessedToBeAnotherClassifier() throws Exception {
        var source = spy(new UzexClient(json));
        doReturn(json.readTree("""
                {"id":8,"status_id":4,"end_date":"2026-12-20T15:00:00",
                 "products":[{"Product_Name":"Paper","Product_Code":"1234567890"}]}
                """)).when(source).request("GetTrade/8/0", null);
        assertThat(source.details(lot(8, "Paper", Map.of())).lines().getFirst().codes()).isEmpty();
    }

    @Test
    void disabledTendersReturnUnavailableWhileBadgeRemainsZero() {
        var service = new TenderService(null, null, null, false);
        assertThat(service.unread(null)).isZero();
        assertThatThrownBy(() -> service.feed(null)).isInstanceOf(GatewayUnavailableException.class);
    }

    @Test
    void smsStaysUnavailableWithoutValidConfiguredRelay() {
        for (String endpoint : List.of("", "http://example.com/sms", "https://", "https://user:password@example.com/sms")) {
            assertThat(new TenderSms(null, json, endpoint, "test").available()).isFalse();
        }
        assertThat(new TenderSms(null, json, "https://relay.example/sms", "").available()).isFalse();
        assertThat(new TenderSms(null, json, "https://relay.example/sms", "test").available()).isTrue();
    }

    @Test
    void sellerEnteredCodeCannotTurnGenericMatchIntoSmsAlert() {
        var codes = Map.of("enkt", "17.12.14.109-00001");
        var model = new TenderMatcher(List.of(lot(1, "Paper", codes)));
        var hits = model.match(List.of(new TenderMatcher.Product(7, "Бумага", "", codes)));
        assertThat(hits.get(1L).getFirst().score()).isLessThan(90);
    }

    @Test
    void oneGenericNounIsNeverEnoughForSmsAndIncompatibleLineSpecsAreRejected() {
        var line = new TenderLot.Line("Paper", "", "Format A3", "10", Map.of());
        var model = new TenderMatcher(List.of(lot(1, "Paper", Map.of()),
                new TenderLot(2, 1, "", "", "", "", "", "", 0, "", List.of(line))));
        var hits = model.match(List.of(new TenderMatcher.Product(7, "Бумага А4", "", Map.of())));
        assertThat(hits.keySet()).containsExactly(1L);
        assertThat(hits.get(1L).getFirst().score()).isLessThan(90);
    }

    @Test
    void bilingualAndExactCodesWithoutIncidentalWordsOrConflictingSpecs() {
        var codes = Map.of("enkt", "17.12.14.109-00001");
        var model = new TenderMatcher(List.of(
                lot(1, "Бумага офисная A4", codes), lot(2, "Бумага офисная A3", codes),
                lot(3, "Газовый двигатель для испытаний трубы", Map.of()), lot(4, "Office paper A4", Map.of())));
        var result = model.match(List.of(new TenderMatcher.Product(10,"ofis qog‘oz A4","",codes),
                new TenderMatcher.Product(11,"Труба техническая 40 мм","",Map.of())));
        assertThat(result.keySet()).containsExactlyInAnyOrder(1L, 4L);
        assertThat(result.get(1L).getFirst().score()).isEqualTo(100);
        assertThat(result.get(4L).getFirst().reason()).isEqualTo("name");
    }

    @Test
    void wordFormsAndSiblingCodesMatchButServicesAndOtherProductClassesDoNot() {
        var model = new TenderMatcher(List.of(
                lot(1, "Насосы центробежные", Map.of("enkt", "28.13.14.110-00010")),
                lot(2, "Задвижка", Map.of("enkt", "28.14.13.120-00001")),
                lot(3, "Ремонт насоса", Map.of()),
                lot(4, "Труба стальная", Map.of("enkt", "24.20.13.120-00001"))));
        var hits = model.match(List.of(
                new TenderMatcher.Product(1, "Насос центробежный", "", Map.of("enkt", "28.13.14.110-00002")),
                new TenderMatcher.Product(2, "Задвижка стальная", "", Map.of()),
                new TenderMatcher.Product(3, "Насос", "", Map.of()),
                new TenderMatcher.Product(4, "Труба", "", Map.of("enkt", "22.21.21.530-00001"))));
        assertThat(hits.keySet()).containsExactlyInAnyOrder(1L, 2L);
        assertThat(hits.get(1L)).extracting(TenderMatcher.Hit::productId).containsExactlyInAnyOrder(1L, 3L);
        assertThat(hits.get(2L).getFirst().score()).isLessThan(90);
    }

    @Test
    void uzbekWarehouseNamesMatchRussianLotsAndTenderSearchFoldsUzbekSpelling() {
        var lot1 = lot(1, "Кирпич керамический", Map.of());
        var lot2 = lot(2, "Цемент портландский М400", Map.of());
        var model = new TenderMatcher(List.of(lot1, lot2));
        var hits = model.match(List.of(
                new TenderMatcher.Product(10, "Keramik g‘isht", "", Map.of()),
                new TenderMatcher.Product(11, "Sement M400", "", Map.of())));
        assertThat(hits.keySet()).containsExactlyInAnyOrder(1L, 2L);
        assertThat(TenderSearch.matches(new TenderService.Card(lot2, List.of(), true, false),
                TenderSearch.normalize("sement").split("\\s+"))).isTrue();
    }

    static TenderLot lot(long id, String title, Map<String,String> codes) {
        return new TenderLot(id, 2, "N", title, "buyer", "city", "100", "UZS", System.currentTimeMillis()+3600000,
                "", List.of(new TenderLot.Line(title, "", "", "1", codes)));
    }
}
