package org.example.ai.warehouse;

import org.example.ai.LocaleNormalizer;
import org.example.ai.provider.ToolCallRequest;
import org.example.ai.tool.ToolResult;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Short, unambiguous requests can go straight to the existing seller-only tools.
 * Full matches deliberately leave named products, filters, jobs and rentals to the normal planner. */
public final class WarehouseTurn {
    private WarehouseTurn() {}

    private static final String INVENTORY = "search_my_inventory";
    private static final String MOVEMENTS = "get_my_stock_operations";
    private static final String LOCATIONS = "get_my_warehouses";

    public static boolean isPrivate(String name) {
        return INVENTORY.equals(name) || MOVEMENTS.equals(name) || LOCATIONS.equals(name);
    }

    public static ToolCallRequest direct(String text, Set<String> roles) {
        if (!roles.contains("SELLER") || text.length() > 160) return null;
        String q = text.toLowerCase(Locale.ROOT).replace('ё', 'е').replaceAll("['‘’ʻʼ`]", "")
                .replaceAll("[^\\p{L}\\p{N}]+", " ").strip();
        if (q.matches("(?:mening )?omborimda(?:gi)? (?:oxirgi |songgi )?harakatlar(?:ni)?(?: korsat(?:ing)?)?")
                || q.matches("(?:покажи )?(?:последние )?движения товаров на моем складе")
                || q.matches("(?:show )?my (?:recent )?stock movements"))
            return new ToolCallRequest("warehouse", MOVEMENTS, Map.of());
        if (q.matches("(?:mening )?omborlarim(?:ni korsat(?:ing)?)?")
                || q.matches("(?:покажи )?мои склады")
                || q.matches("(?:show |list )?my warehouses"))
            return new ToolCallRequest("warehouse", LOCATIONS, Map.of());
        String state;
        if (q.matches("(?:nima|nma|nimalar|qaysi|qanday)(?: ma[hx]sulotlar| tovarlar)? (?:mening )?omborimda (?:bor|qolgan)")
                || q.matches("(?:mening )?omborimda (?:nima|nma|nimalar|(?:qaysi|qanday) ma[hx]sulotlar)(?: bor| qolgan)?")
                || q.matches("omborimdagi ma[hx]sulotlar(?:ni korsat(?:ing)?)?")
                || q.matches("что (?:у меня на складе|на моем складе)")
                || q.matches("(?:what is|whats) in my warehouse|(?:show |list )?my inventory"))
            state = "ALL";
        else if (q.matches("(?:(?:mening )?omborimda(?:gi)? (?:nima|nma|nimalar|qaysi|qanday)(?: ma[hx]sulotlar| tovarlar)?|(?:qaysi|qanday) ma[hx]sulotlar omborimda|omborimdagi ma[hx]sulotlar) (?:kam(?: qolgan| qoldi)?|kamayib qolgan|kamaygan|tugayapti|tugamoqda)")
                || q.matches("(?:что|какие товары) (?:заканчивается|заканчиваются|на исходе) (?:у меня на складе|на моем складе|на складе)")
                || q.matches("(?:what|which)(?: products| items)? (?:is|are) (?:running )?low in my warehouse|(?:show )?my low stock"))
            state = "LOW";
        else if (q.matches("omborimda (?:nima|nma|nimalar|qaysi ma[hx]sulotlar) (?:tugagan|tugadi|qolmagan)")
                || q.matches("(?:что закончилось|какие товары закончились) (?:на моем складе|у меня на складе)")
                || q.matches("what is out of stock in my warehouse"))
            state = "OUT";
        else return null;
        return new ToolCallRequest("warehouse", INVENTORY, Map.of("stockState", state));
    }

    /** Plain lists are sent live instead of cards, never added to saved assistant text. */
    public static String plainRows(ToolResult result) {
        if (!result.success() || !"PLAIN_TEXT".equals(result.data().get("presentation"))
                || !(result.data().get("items") instanceof List<?> rows)) return "";
        var lines = new StringBuilder();
        for (Object row : rows) {
            if (!(row instanceof Map<?, ?> item)) continue;
            Object label = item.get("name");
            if (label == null) label = item.get("sku");
            if (label == null) label = "#" + item.get("id");
            lines.append("\n• ").append(label.toString().replaceAll("[^\\p{L}\\p{N} .,'’/-]", " "));
            if (item.get("type") != null) lines.append(" — ").append(item.get("type").toString().replaceAll("[^A-Z_]", ""));
            Object quantity = item.containsKey("quantityChange") ? item.get("quantityChange") : item.get("available");
            if (quantity instanceof Number) lines.append(": ").append(quantity);
        }
        return lines.toString();
    }

    public static String summary(ToolCallRequest call, ToolResult result, String text, String locale) {
        String q = text.toLowerCase(Locale.ROOT);
        String language = q.contains("ombor") ? "uz" : q.contains("склад") ? "ru"
                : q.contains("my warehouse") || q.contains("my inventory") || q.contains("my recent stock")
                ? "en" : LocaleNormalizer.normalize(locale);
        int i = switch (language) { case "uz" -> 0; case "en" -> 1; default -> 2; };
        if (!result.success()) {
            if (Integer.valueOf(403).equals(result.httpStatus()))
                return List.of("Omborga kirish huquqingizni tekshiring.", "Check your company's warehouse access.",
                        "Проверьте права доступа к складу вашей компании.").get(i);
            return List.of("Ombor ma’lumotlarini olib bo‘lmadi. Qayta urinib ko‘ring.",
                    "I couldn't check the warehouse. Please try again.",
                    "Не удалось проверить склад. Попробуйте ещё раз.").get(i);
        }
        boolean empty = result.data().get("items") instanceof List<?> rows && rows.isEmpty();
        if (empty) return List.of("Bu so‘rov bo‘yicha omborda natija topilmadi.",
                "No warehouse records matched this request.", "По этому запросу на складе ничего не найдено.").get(i);
        if (MOVEMENTS.equals(call.name())) return List.of("Ombordagi harakatlar:", "Stock movements:", "Движения товаров:").get(i);
        if (LOCATIONS.equals(call.name())) return List.of("Omborlaringiz:", "Your warehouses:", "Ваши склады:").get(i);
        return switch (String.valueOf(call.args().get("stockState"))) {
            case "LOW" -> List.of("Zaxirasi kam qolgan mahsulotlar (faqat minimal chegaraga yetgan omborlar):",
                    "Low stock by location (only locations at or below their minimum):",
                    "Заканчиваются товары (только склады с низким остатком):").get(i);
            case "OUT" -> List.of("Tugagan mahsulotlar:", "Out of stock by location:", "Нет в наличии по складам:").get(i);
            default -> List.of("Omboringizdagi mahsulotlar:", "Your inventory:", "Товары на вашем складе:").get(i);
        };
    }
}
