package org.example.controller;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.example.ai.LocaleNormalizer;
import org.example.ai.autofill.ClassifierLinks;
import org.example.ai.autofill.ClassifierSearch;
import org.example.ai.autofill.CodeOption;
import org.example.ai.autofill.ProductReference;
import org.example.ai.autofill.SellerDirectories;
import org.example.ai.error.AiChatException;
import org.example.ai.error.AiErrorCode;
import org.example.ai.guardrail.RpmRateLimiter;
import org.example.dto.ApiResponse;
import org.example.security.AiSecurityUtil;
import org.springframework.context.annotation.Lazy;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;

@RestController
@RequestMapping("/api/v1/ai/seller")
@PreAuthorize("hasRole('SELLER')")
public class SellerAutofillController {
    public record Query(@NotBlank @Size(max = 160) String query, boolean external) { }
    public record Anchor(@NotBlank @Size(max = 5) String field, @NotBlank @Size(max = 18) String code, boolean retry) { }
    private final ProductReference catalog;
    private final SellerDirectories directories;
    private final ClassifierLinks links;
    private final ClassifierSearch search;
    private final RpmRateLimiter limiter;

    public SellerAutofillController(@Lazy ProductReference catalog, SellerDirectories directories,
                                    ClassifierLinks links, ClassifierSearch search, RpmRateLimiter limiter) {
        this.catalog = catalog;
        this.directories = directories;
        this.links = links;
        this.search = search;
        this.limiter = limiter;
    }

    @PostMapping("/classify")
    public ApiResponse<List<CodeOption>> classify(@Valid @RequestBody Query request,
            @RequestHeader(value = "Accept-Language", required = false) String language) throws IOException {
        String query = checked(request.query());
        boolean uz = LocaleNormalizer.normalize(language).equals("uz");
        if (request.external()) {
            limit("suggest", 30);
            return ApiResponse.successResponse(search.suggest(query, uz));
        }
        limit("catalog", 90);
        return ApiResponse.successResponse(catalog.search(query, uz));
    }

    @PostMapping("/classify/names")
    public ApiResponse<List<CodeOption>> names(@Valid @RequestBody Query request,
            @RequestHeader(value = "Accept-Language", required = false) String language) {
        String query = checked(request.query());
        limit("names", 120);
        boolean uz = LocaleNormalizer.normalize(language).equals("uz");
        List<CodeOption> local = catalog.names(query, uz);
        if (!uz) return ApiResponse.successResponse(local);
        List<CodeOption> officialEnkt = directories.enktNames(query);
        if (officialEnkt == null || officialEnkt.isEmpty()) return ApiResponse.successResponse(local);
        return ApiResponse.successResponse(mergeUzbekNames(local, officialEnkt));
    }

    private static List<CodeOption> mergeUzbekNames(List<CodeOption> local, List<CodeOption> officialEnkt) {
        var merged = new LinkedHashMap<String, CodeOption>();
        // Keep exact/top local Uzbek names alongside official Uzbek Latin ENKT names before any Cyrillic fallback.
        List<CodeOption> localUz = local.stream().filter(o -> !hasCyrillic(o.name())).toList();
        List<CodeOption> localFallback = local.stream().filter(o -> hasCyrillic(o.name())).toList();
        int i = 0, j = 0;
        while (merged.size() < 8 && (i < officialEnkt.size() || j < localUz.size())) {
            if (j < localUz.size()) putUnique(merged, localUz.get(j++));
            if (merged.size() < 8 && i < officialEnkt.size()) putUnique(merged, officialEnkt.get(i++));
        }
        for (CodeOption item : localFallback) {
            if (merged.size() == 8) break;
            putUnique(merged, item);
        }
        return List.copyOf(merged.values());
    }

    private static void putUnique(LinkedHashMap<String, CodeOption> target, CodeOption item) {
        String key = item.name().toLowerCase(Locale.ROOT).replaceAll("['’‘ʻʼ`´]", "").replaceAll("\\s+", " ").strip();
        target.putIfAbsent(key, item);
    }

    private static boolean hasCyrillic(String text) {
        return text.codePoints().anyMatch(cp -> Character.UnicodeScript.of(cp) == Character.UnicodeScript.CYRILLIC);
    }

    @PostMapping("/classify/related")
    public ApiResponse<ClassifierLinks.Result> related(@Valid @RequestBody Anchor anchor,
            @RequestHeader(value = "Accept-Language", required = false) String language) throws IOException {
        limit("links", 24);
        boolean uz = LocaleNormalizer.normalize(language).equals("uz");
        var result = links.lookup(anchor.field(), anchor.code(), uz ? "uz" : "ru", anchor.retry());
        var items = new ArrayList<>(catalog.byMxik(anchor.code(), uz));
        items.addAll(result.items());
        return ApiResponse.successResponse(new ClassifierLinks.Result(result.status(), items));
    }

    @PostMapping("/companies")
    public ApiResponse<SellerDirectories.Companies> companies(@Valid @RequestBody Query request,
            @RequestHeader(value = "Accept-Language", required = false) String language) throws IOException {
        String query = checked(request.query());
        if (query.matches("[0-9 ]+") && !query.matches("[0-9]{9}")) throw new IllegalArgumentException("Invalid TIN");
        limit("orginfo", 40);
        return ApiResponse.successResponse(directories.companies(query, LocaleNormalizer.normalize(language)));
    }

    private String checked(String value) {
        String query = value.strip();
        if (query.length() < 3 || query.chars().anyMatch(Character::isISOControl))
            throw new IllegalArgumentException("Invalid query");
        return query;
    }

    private void limit(String scope, int rpm) {
        if (!limiter.tryConsume(scope + ":" + AiSecurityUtil.requireSub(), rpm))
            throw new AiChatException(AiErrorCode.RATE_LIMITED, "Please try again later.");
    }

    // Its cause is an IOException, which must not be reported as a provider outage.
    @ExceptionHandler(HttpMessageNotReadableException.class)
    @ResponseStatus(org.springframework.http.HttpStatus.BAD_REQUEST)
    public ApiResponse<Void> unreadable() {
        return ApiResponse.errorResponse("Invalid request");
    }

    @ExceptionHandler(IOException.class)
    @ResponseStatus(org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE)
    public ApiResponse<Void> unavailable() {
        return ApiResponse.errorResponse("Directory unavailable");
    }
}
