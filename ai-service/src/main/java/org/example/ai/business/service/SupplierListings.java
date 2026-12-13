package org.example.ai.business.service;

import org.example.ai.business.index.CompanyEmbeddingRepository;
import org.example.ai.business.index.CompanySearchHit;
import org.example.ai.business.remote.PublicBusinessClient;
import org.example.ai.business.remote.RemoteBusinessProduct;
import org.springframework.stereotype.Service;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/** A company name or embedding alone never proves that it sells a product. */
@Service
public class SupplierListings {
    private final PublicBusinessClient catalog;
    private final CompanyEmbeddingRepository companies;

    public SupplierListings(PublicBusinessClient catalog, CompanyEmbeddingRepository companies) {
        this.catalog = catalog;
        this.companies = companies;
    }

    public List<CompanySearchHit> find(String product, Long categoryId, Long regionId, int limit) {
        var owners = new LinkedHashSet<Long>();
        for (String term : terms(product)) {
            var page = catalog.supplierProducts(term, categoryId, regionId);
            if (page == null || page.items() == null) throw new IllegalStateException("Catalog unavailable");
            for (RemoteBusinessProduct item : page.items()) {
                if (item == null || !item.publiclyVisible() || item.companyId() <= 0 || item.name() == null) continue;
                if (categoryId != null && !categoryId.equals(item.categoryId())) continue;
                if (matches(item.name(), term)) owners.add(item.companyId());
            }
        }
        if (owners.isEmpty()) return List.of();
        return companies.verifiedOwners(owners, limit);
    }

    // Catalog q is a literal product-name substring. Expand only a whole product term,
    // never a more specific request such as "steel pipe" into arbitrary metal products.
    static List<String> terms(String product) {
        String q = product.strip().toLowerCase(Locale.ROOT).replaceAll("\\s+", " ")
                .replaceFirst("^(bulk |wholesale |оптом )", "");
        if (q.length() < 2 || q.length() > 160 || q.matches(".*[%_\\\\].*")
                || q.codePoints().noneMatch(Character::isLetterOrDigit)) {
            throw new IllegalArgumentException("Specify the product name only");
        }
        return switch (q) {
            case "metal", "metall", "металл", "металла", "металлы", "металлопрокат", "металлопродукция" ->
                    List.of("metal", "металл", "po'lat", "steel", "сталь", "armatura", "арматур");
            case "steel", "сталь", "стали", "po'lat", "po‘lat", "poʻlat" ->
                    List.of("steel", "сталь", "стальн", "po'lat", "po‘lat", "poʻlat");
            case "armatura", "арматура", "арматуры", "rebar" -> List.of("armatura", "арматур", "rebar");
            case "cement", "sement", "цемент", "цемента" -> List.of("cement", "sement", "цемент");
            default -> List.of(q);
        };
    }

    static boolean matches(String name, String term) {
        String stem = switch (term) {
            case "металл", "арматур", "стальн" -> "\\p{L}*";
            case "metal" -> "l?";
            default -> "";
        };
        return Pattern.compile("(?<![\\p{L}\\p{N}])" + Pattern.quote(term) + stem + "(?!\\p{L})")
                .matcher(name.toLowerCase(Locale.ROOT)).find();
    }
}
