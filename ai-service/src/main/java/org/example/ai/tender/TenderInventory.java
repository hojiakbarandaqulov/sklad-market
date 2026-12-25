package org.example.ai.tender;

import com.fasterxml.jackson.databind.JsonNode;
import org.example.ai.autofill.CodeOption;
import org.example.ai.embedding.PublicCatalogClient;
import org.example.ai.gateway.GatewayUnavailableException;
import org.example.ai.tool.ToolExecutionContext;
import org.example.ai.warehouse.WarehouseClient;
import org.springframework.stereotype.Component;

import java.util.*;

@Component
class TenderInventory {
    private final WarehouseClient warehouse;
    private final PublicCatalogClient catalog;
    private volatile Map<Long, String> categories = Map.of();
    private volatile long nextRefresh;

    TenderInventory(WarehouseClient warehouse, PublicCatalogClient catalog) {
        this.warehouse = warehouse;
        this.catalog = catalog;
    }

    TenderStore.Owner owner(ToolExecutionContext context) {
        return new TenderStore.Owner(context.userSub(), warehouse.ownCompany(context));
    }

    List<TenderMatcher.Product> snapshot(ToolExecutionContext context, long company) {
        var names = categories;
        var products = new LinkedHashMap<Long, TenderMatcher.Product>();
        Set<Long> seen = new HashSet<>();
        long total = -1;
        for (int page = 1; total < 0 || seen.size() < total; page++) {
            var batch = warehouse.availableInventory(page, company, context);
            if (total < 0) total = batch.total();
            if (batch.total() != total || batch.items().size() != Math.min(total - seen.size(), 100))
                throw incomplete();
            for (JsonNode row : batch.items()) {
                if (!seen.add(row.path("id").asLong())) throw incomplete();
                // Stock whose catalog card was deleted has no name to match. It must not block the other products.
                if (!row.path("catalogCardAvailable").asBoolean() || row.path("availableQuantity").asDouble() <= 0) continue;
                JsonNode card = row.path("product");
                long id = card.path("id").asLong();
                if (id <= 0 || id != row.path("productId").asLong() || company != card.path("companyId").asLong())
                    throw incomplete();
                var codes = new HashMap<String, String>();
                for (String field : List.of("enkt", "mxik", "tnved", "skp")) {
                    String value = card.path("attributes").path(field).asText("").strip();
                    if (CodeOption.valid(field, value)) codes.put(field, value);
                }
                products.put(id, new TenderMatcher.Product(id, UzexClient.text(card, "name", 240),
                        names.getOrDefault(card.path("categoryId").asLong(), ""), codes));
            }
        }
        return List.copyOf(products.values());
    }

    // Optional public enrichment. Never make the seller wait for the category service.
    void refreshCategories() {
        if (nextRefresh > System.currentTimeMillis()) return;
        nextRefresh = System.currentTimeMillis() + 3600000;
        Map<Long, String> names = new HashMap<>();
        for (int i = 0; i < 30; i++) {
            var page = catalog.fetchCategories(i, 200, "RU");
            if (page == null || page.content() == null) return;
            for (var category : page.content()) {
                if (category.id() != null && category.displayName("ru") != null)
                    names.put(category.id(), category.displayName("ru"));
            }
            if (page.content().size() < 200) break;
        }
        categories = Map.copyOf(names);
    }

    private static GatewayUnavailableException incomplete() {
        return new GatewayUnavailableException("Incomplete inventory", null);
    }
}
