package org.example.service.impl;

import lombok.RequiredArgsConstructor;
import org.example.client.CompanyClient;
import org.example.client.dto.CompanyMapSummaryRequest;
import org.example.client.dto.CompanyMapSummaryResponse;
import org.example.dto.*;
import org.example.dto.banner.BannerResponse;
import org.example.dto.product.ProductDto;
import org.example.dto.product.ProductResponse;
import org.example.dto.product.ProductSearchResponse;
import org.example.entity.Product;
import org.example.enums.*;
import org.example.enums.Currency;
import org.example.exp.AppBadException;
import org.example.repository.ProductRepository;
import org.example.service.BannerService;
import org.example.service.CatalogService;
import org.example.service.ProductSearchService;
import org.example.service.ResourceBundleService;
import org.modelmapper.ModelMapper;
import org.springframework.data.domain.*;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.*;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class CatalogServiceImpl implements CatalogService {
    private final ProductRepository productRepository;
    private final ProductServiceImpl productService;
    private final BannerService bannerService;
    private final ModelMapper modelMapper;
    private final ResourceBundleService resourceBundleService;
    private final CompanyClient companyClient;
    private final ProductSearchService productSearchService;

    @Override
    public PagedResponse<ProductResponse> getCatalog(String q, String category, Long regionId, String currency, int page, int perPage, AppLanguage language) {
        return queryProducts(q, category, regionId, currency, page, perPage);
    }

    @Override
    public PagedResponse<ProductResponse> getCatalog(String q, String category, Long regionId, String currency,
                                                     int page, int perPage, AppLanguage language,
                                                     LocationType type, Long id) {
        if ((type == null) != (id == null)) {
            throw new IllegalArgumentException("type and id must be provided together");
        }
        if (id != null && id <= 0) {
            throw new IllegalArgumentException("id must be positive");
        }
        Specification<Product> locationFilter = null;
        if (type != null) {
            String field = type == LocationType.COMPANY ? "companyId" : "pickupBranchId";
            locationFilter = (root, query, cb) -> cb.and(
                    cb.equal(root.get(field), id),
                    cb.isNull(root.get("deletedAt")));
        }
        return queryProducts(q, category, regionId, currency, page, perPage, locationFilter);
    }

    @Override
    public PagedResponse<ProductResponse> search(String q, String category, Long regionId, int page, int perPage, AppLanguage language) {
        return queryProducts(q, category, regionId, null, page, perPage);
    }

    @Override
    public SuggestionResponse suggestions(String q, AppLanguage language) {
        if (q == null || q.trim().length() < 2) {
            return new SuggestionResponse(List.of());
        }
        List<String> suggestions = productSearchService.search(q.trim(), 1, 10).stream()
                .map(ProductSearchResponse::getName)
                .filter(Objects::nonNull)
                .distinct()
                .limit(10)
                .toList();
        return new SuggestionResponse(suggestions);
    }

    @Override
    public CatalogFilterResponse filters(String category, AppLanguage language) {
        // 1) category ni bir marta parse qilamiz (noto'g'ri bo'lsa bo'sh javob)
        Long categoryId = null;
        if (category != null && !category.isBlank()) {
            try {
                categoryId = Long.valueOf(category);
            } catch (NumberFormatException e) {
                return CatalogFilterResponse.builder()
                        .minPrice(BigDecimal.valueOf(0.0))
                        .maxPrice(BigDecimal.valueOf(0.0))
                        .attributes(Map.of())
                        .build();
            }
        }

        // 2) visible productlar + category filtri
        Long finalCategoryId = categoryId;
        List<Product> products = productRepository.findAll().stream()
                .filter(this::isVisible)
                .filter(p -> finalCategoryId == null || finalCategoryId.equals(p.getCategoryId()))
                .toList();

        // 3) min/max price (sizda price Double)
        BigDecimal minPrice = products.stream()
                .map(Product::getPrice)
                .filter(Objects::nonNull)
                .min(BigDecimal::compareTo)
                .orElse(BigDecimal.valueOf(0.0));

        BigDecimal maxPrice = products.stream()
                .map(Product::getPrice)
                .filter(Objects::nonNull)
                .max(BigDecimal::compareTo)
                .orElse(BigDecimal.valueOf(0.0));

/*        // 4) regionlar
        List<Long> regionIds = products.stream()
                .map(Product::getRegionId)
                .filter(Objects::nonNull)
                .distinct()
                .toList();*/

        // 5) attributes yig'ish (toString() parse qilmaymiz, mapning o'zini ishlatamiz)
        Map<String, List<String>> attributes = new LinkedHashMap<>();

        for (Product product : products) {
            Map<String, Object> attrs = product.getAttributesJsonb();
            if (attrs == null || attrs.isEmpty()) continue;

            attrs.forEach((key, value) -> {
                if (value == null) return;

                if (value instanceof Collection<?> collection) {
                    for (Object item : collection) {
                        if (item != null) {
                            attributes.computeIfAbsent(key, k -> new ArrayList<>())
                                    .add(String.valueOf(item));
                        }
                    }
                } else {
                    attributes.computeIfAbsent(key, k -> new ArrayList<>())
                            .add(String.valueOf(value));
                }
            });
        }

        // 6) attribute value larni unique qilamiz
        attributes.replaceAll((k, v) -> v.stream().distinct().toList());

        return CatalogFilterResponse.builder()
                .minPrice(minPrice)
                .maxPrice(maxPrice)
                .attributes(attributes)
                .build();
    }

    @Override
    public List<CategoryCountResponse> categoryCounts(AppLanguage language) {
        return productRepository.countVisibleProductsByCategory(ProductModerationStatus.APPROVED);
    }

    @Override
    public CatalogHomepageResponse homepage(AppLanguage language) {
        List<ProductResponse> featured = productRepository.findTop8ByModerationStatusAndIsActiveTrueAndIsPromotedTrueAndDeletedAtIsNullOrderByCreatedAtDesc(ProductModerationStatus.APPROVED)
                .stream().map(productService::toResponse).toList();
        List<ProductResponse> latest = productRepository.findTop8ByModerationStatusAndIsActiveTrueAndDeletedAtIsNullOrderByCreatedAtDesc(ProductModerationStatus.APPROVED)
                .stream().map(productService::toResponse).toList();
        List<BannerResponse> bannerUrl = bannerService.getAllBanners(language);
        return CatalogHomepageResponse.builder()
                .featuredProducts(featured)
                .newProducts(latest)
                .banners(bannerUrl)
                .topCategories(latest.stream().map(ProductResponse::getCategoryId).filter(Objects::nonNull).distinct().toList())
                .verifiedCompanies(latest.stream().map(ProductResponse::getCompanyId).filter(Objects::nonNull).distinct().toList())
                .build();
    }

    @Override
    public PageImpl<ProductResponse> getSaleTypeFilterProduct(int page, int perPage, Boolean wholeSale, Boolean retail, AppLanguage language) {
        PageRequest pagable = PageRequest.of(page - 1, perPage);
        Page<Product> product = productRepository.findBySaleTypeAndDeletedAtIsNull(wholeSale, retail, pagable);

        List<ProductResponse> list = product.getContent().stream()
                .map(this::toProductResponse)
                .collect(Collectors.toList());

        return new PageImpl<>(list, pagable, product.getTotalElements());
    }

    @Override
    public PageImpl<ProductDto> getPopularProduct(int page, int size) {
        Pageable pageable = PageRequest.of(page - 1, size);
        Page<Product> products = productRepository.findByModerationStatusAndIsActiveTrueAndDeletedAtIsNullOrderByIsPromotedDescViewsCountCacheDesc(ProductModerationStatus.APPROVED, pageable);
        List<ProductDto> list = products.getContent().stream()
                .map(this::toPopularProductResponse)
                .collect(Collectors.toList());
        return new PageImpl<>(list, pageable, products.getTotalElements());
    }

    @Override
    public PagedResponse<CatalogMapItemResponse> getCatalogMap(String q, String category, Long regionId, Long districtId, int page, int perPage, AppLanguage language) {
        int safePage = Math.max(page, 1);
        int safePerPage = Math.min(Math.max(perPage, 1), 100);

        Specification<Product> spec = (root, query, cb) -> cb.and(
                cb.equal(root.get("moderationStatus"), ProductModerationStatus.APPROVED),
                cb.isTrue(root.get("isActive")),
                cb.isNull(root.get("deletedAt"))
        );

        if (q != null && !q.isBlank()) {
            String keyword = "%" + q.trim().toLowerCase() + "%";
            spec = spec.and((root, query, cb) -> cb.like(cb.lower(root.get("name")), keyword));
        }

        if (category != null && !category.isBlank()) {
            try {
                Long categoryId = Long.valueOf(category);
                spec = spec.and((root, query, cb) -> cb.equal(root.get("categoryId"), categoryId));
            } catch (NumberFormatException ignored) {
            }
        }

        if (regionId != null) {
            if (regionId <= 0) {
                throw new IllegalArgumentException("regionId must be positive");
            }
            List<Long> regionCompanyIds = companyClient.getCompanyIdsByRegion(regionId);
            spec = spec.and((root, query, cb) -> regionCompanyIds.isEmpty()
                    ? cb.disjunction()
                    : root.get("companyId").in(regionCompanyIds));
        }

        if (districtId != null) {
            spec = spec.and((root, query, cb) -> cb.equal(root.get("districtId"), districtId));
        }

        PageRequest pageable = PageRequest.of(safePage - 1, safePerPage);
        Page<Product> productPage = productRepository.findAll(spec, pageable);

        List<Long> companyIds = productPage.getContent().stream()
                .map(Product::getCompanyId)
                .filter(Objects::nonNull)
                .distinct()
                .toList();

        if (companyIds.isEmpty()) {
            return new PagedResponse<>(List.of(), new PageMeta(0, safePage, safePerPage, 0));
        }

        CompanyMapSummaryRequest request = new CompanyMapSummaryRequest();
        request.setCompanyIds(companyIds);

        List<CompanyMapSummaryResponse> summaries = companyClient.getMapSummaries(request);
        Map<Long, CompanyMapSummaryResponse> summaryMap = summaries.stream()
                .collect(Collectors.toMap(CompanyMapSummaryResponse::getCompanyId, c -> c, (a, b) -> a));

        List<CatalogMapItemResponse> items = productPage.getContent().stream()
                .map(product -> {
                    CompanyMapSummaryResponse company = summaryMap.get(product.getCompanyId());
                    if (company == null) {
                        return null;
                    }

                    CatalogMapItemResponse item = new CatalogMapItemResponse();
                    item.setProductId(product.getId());
                    item.setProductName(product.getName());
                    item.setProductSlug(product.getSlug());
                    item.setCompanyId(product.getCompanyId());
                    item.setCompanyName(company.getCompanyName());
                    item.setCompanySlug(company.getSlug());
                    item.setCompanyAddress(company.getCompanyAddress());
                    item.setLat(company.getLat());
                    item.setLng(company.getLng());
                    item.setPrice(product.getPrice());
                    item.setCurrency(product.getCurrency());
                    item.setVerifiedCompany(company.getVerificationStatus());
                    return item;
                })
                .filter(Objects::nonNull)
                .toList();

        return new PagedResponse<>(
                items,
                new PageMeta(productPage.getTotalElements(), safePage, safePerPage, productPage.getTotalPages())
        );
    }

    @Override
    public PageImpl<ProductResponse> getProductFilterPrice(BigDecimal fromPrice, BigDecimal toPrice, Pageable pageable) {

        Page<Product> products = productRepository.findByPrice(fromPrice, toPrice, pageable);

        List<ProductResponse> responses = products.getContent()
                .stream()
                .map(this::toProductResponse)
                .toList();
        return new PageImpl<>(responses, pageable, products.getTotalElements());
    }

    @Override
    public PageImpl<ProductResponse> getLocationFilterProduct(Long regionId, int page, int perPage, AppLanguage language) {
        if (regionId == null || regionId <= 0) {
            throw new IllegalArgumentException("regionId must be positive");
        }
        validatePagination(page, perPage);
        PageRequest pageRequest = PageRequest.of(page - 1, perPage,
                Sort.by("createdAt").descending()
                        .and(Sort.by("id").descending()));

        List<Long> companyIds = companyClient.getCompanyIdsByRegion(regionId);
        if (companyIds.isEmpty()) {
            return new PageImpl<>(List.of(), pageRequest, 0);
        }
        Page<Product> products = productRepository.findByCompanyIdInAndModerationStatusAndIsActiveTrueAndDeletedAtIsNull(
                companyIds, ProductModerationStatus.APPROVED, pageRequest);
        List<ProductResponse> responses = products.getContent().stream()
                .map(productService::toResponse)
                .toList();
        return new PageImpl<>(responses, pageRequest, products.getTotalElements());
    }

    @Override
    public PagedResponse<ProductResponse> homepageProducts(
            CatalogTab tab, CatalogSaleType saleType, BigDecimal fromPrice, BigDecimal toPrice, Currency currency, AppLanguage language,
            int page, int perPage) {
        validatePagination(page, perPage);

        if (fromPrice != null && fromPrice.compareTo(BigDecimal.ZERO) < 0 || toPrice != null && toPrice.compareTo(BigDecimal.ZERO) < 0) {
            throw new AppBadException(resourceBundleService.getMessage("prices.negative", language));
        }
        if (fromPrice != null && toPrice != null && fromPrice.compareTo(toPrice) > 0) {
            throw new AppBadException(resourceBundleService.getMessage("prices.range.invalid", language));
        }

        // Bosh sahifaga faqat tasdiqlangan, faol mahsulotlar chiqadi.
        Specification<Product> spec = (root, query, cb) -> cb.and(
                cb.equal(root.get("moderationStatus"), ProductModerationStatus.APPROVED),
                cb.isTrue(root.get("isActive")),
                cb.isNull(root.get("deletedAt"))
        );

        if (saleType != null) {
            String field = saleType == CatalogSaleType.WHOLESALE ? "wholeSale" : "retail";
            spec = spec.and((root, query, cb) -> cb.isTrue(root.get(field)));
        }

        // Narx bo‘yicha solishtirishda bitta valyutani olamiz.
        Currency filterCurrency = tab == CatalogTab.TOP_PRICES && currency == null
                ? Currency.UZS : currency;

        if (filterCurrency != null) {
            spec = spec.and((root, query, cb) ->
                    cb.equal(root.get("currency"), filterCurrency));
        }

        if (tab == CatalogTab.TOP_PRICES) {
            spec = spec.and((root, query, cb) -> cb.and(
                    cb.greaterThan(root.<BigDecimal>get("price"), BigDecimal.ZERO),
                    root.get("priceType").in(PriceType.FIXED, PriceType.FROM_PRICE)
            ));
        }

        if (fromPrice != null) {
            spec = spec.and((root, query, cb) ->
                    cb.greaterThanOrEqualTo(
                            root.<BigDecimal>get("price"), fromPrice));
        }

        if (toPrice != null) {
            spec = spec.and((root, query, cb) ->
                    cb.lessThanOrEqualTo(
                            root.<BigDecimal>get("price"), toPrice));
        }

        Sort sort = switch (tab) {
            case FOR_YOU -> Sort.by(Sort.Direction.DESC, "createdAt");
            case POPULAR -> Sort.by(
                    Sort.Direction.DESC, "viewsCountCache", "favoritesCountCache");
            case TOP_PRICES -> Sort.by(Sort.Direction.ASC, "price");
        };

        // Qiymatlar teng bo‘lsa, sahifalash tartibi barqaror qoladi.
        Pageable pageable = PageRequest.of(page - 1, perPage,
                sort.and(Sort.by(Sort.Direction.DESC, "id")));

        Page<ProductResponse> result = productRepository.findAll(spec, pageable)
                .map(productService::toResponse);
        return ServiceHelper.toPagedResponse(result);
    }

    @Override
    public PageImpl<ProductResponse> discountsProducts(CatalogSaleType saleType, AppLanguage language, int page, int perPage) {
        validatePagination(page, perPage);

        Specification<Product> spec = (root, query, cb) -> cb.and(
                cb.greaterThan(root.get("discountPercent"), 0),
                cb.equal(root.get("moderationStatus"), ProductModerationStatus.APPROVED),
                cb.isTrue(root.get("isActive")),
                cb.isNull(root.get("deletedAt")),
                cb.greaterThan(root.<BigDecimal>get("price"), BigDecimal.ZERO),
                root.get("priceType").in(PriceType.FIXED, PriceType.FROM_PRICE)
        );
        if (saleType != null) {
            String field = saleType == CatalogSaleType.WHOLESALE
                    ? "wholeSale"
                    : "retail";

            spec = spec.and((root, query, cb) ->
                    cb.isTrue(root.<Boolean>get(field)));
        }
        Pageable pageable = PageRequest.of(page - 1, perPage, Sort.by(Sort.Direction.DESC, "id"));
        Page<Product> response = productRepository.findAll(spec, pageable);
        List<ProductResponse> responseList =
                response.stream()
                        .map(productService::toResponse)
                        .toList();
        return new PageImpl<>(responseList, pageable, response.getTotalElements());
    }

    private ProductDto toPopularProductResponse(Product p) {
        ProductDto res = new ProductDto();
        res.setId(p.getId());
        res.setName(p.getName());
        res.setSlug(p.getSlug());
        res.setPrice(p.getPrice());
        res.setPriceType(p.getPriceType());
        res.setWholeSale(p.getWholeSale());
        res.setRetail(p.getRetail());
        res.setCurrency(p.getCurrency());
//        res.setImages(p.getImages());           // images
        res.setViewsCountCache(p.getViewsCountCache());
        res.setFavoritesCountCache(p.getFavoritesCountCache());
        res.setIsPromoted(p.getIsPromoted());
        return res;
    }

    private ProductResponse toProductResponse(Product p) {
        ProductResponse res = new ProductResponse();
        res.setId(p.getId());
        res.setCompanyId(p.getCompanyId());
        res.setSellerId(p.getSellerId());
        res.setCategoryId(p.getCategoryId());
        res.setName(p.getName());
        res.setSlug(p.getSlug());
        res.setShortDescription(p.getShortDescription());
        res.setDescription(p.getDescription());
        res.setPriceType(p.getPriceType());
        res.setPrice(p.getPrice());
        res.setCurrency(p.getCurrency());
        res.setAttributes(p.getAttributesJsonb());
        res.setStatus(p.getModerationStatus());           // PENDING
        res.setIsActive(p.getIsActive());
        res.setIsPromoted(p.getIsPromoted());
        res.setPromotedUntil(p.getPromotedUntil());
        res.setRejectReason(p.getRejectReason());
        res.setViewsCountCache(p.getViewsCountCache());
        res.setFavoritesCountCache(p.getFavoritesCountCache());
        res.setCreatedAt(p.getCreatedAt());
//        res.setImages(p.getImages());           // images
        return res;
    }

    private PagedResponse<ProductResponse> queryProducts(String q, String category, Long regionId, String currency, int page, int perPage) {
        return queryProducts(q, category, regionId, currency, page, perPage, null);
    }

    private PagedResponse<ProductResponse> queryProducts(String q, String category, Long regionId, String currency,
                                                         int page, int perPage, Specification<Product> locationFilter) {
        validatePagination(page, perPage);
        Specification<Product> spec = (root, query, cb) -> cb.and(
                cb.equal(root.get("moderationStatus"), ProductModerationStatus.APPROVED),
                cb.isTrue(root.get("isActive")),
                cb.isNull(root.get("deletedAt"))
        );
        if (q != null && !q.isBlank()) {
            String keyword = "%" + q.trim().toLowerCase(Locale.ROOT) + "%";
            spec = spec.and((root, query, cb) -> cb.like(cb.lower(root.get("name")), keyword));
        }
        if (category != null && !category.isBlank()) {
            final Long categoryId;
            try {
                categoryId = Long.valueOf(category.trim());
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("category must be a positive numeric ID");
            }
            if (categoryId <= 0) {
                throw new IllegalArgumentException("category must be a positive numeric ID");
            }
            spec = spec.and((root, query, cb) -> cb.equal(root.get("categoryId"), categoryId));
        }
        if (currency != null && !currency.isBlank()) {
            final Currency normalized;
            try {
                normalized = Currency.valueOf(currency.trim().toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException("currency must be UZS or USD");
            }
            spec = spec.and((root, query, cb) -> cb.equal(root.get("currency"), normalized));
        }
        if (regionId != null) {
            if (regionId <= 0) {
                throw new IllegalArgumentException("regionId must be positive");
            }
            List<Long> regionCompanyIds = companyClient.getCompanyIdsByRegion(regionId);
            spec = spec.and((root, query, cb) -> regionCompanyIds.isEmpty()
                    ? cb.disjunction()
                    : root.get("companyId").in(regionCompanyIds));
        }
        if (locationFilter != null) {
            spec = spec.and(locationFilter);
        }
        PageRequest pageable = PageRequest.of(page - 1, perPage,
                Sort.by("createdAt").descending().and(Sort.by("id").descending()));
        Page<Product> result = productRepository.findAll(spec, pageable);
        return ServiceHelper.toPagedResponse(result.map(productService::toResponse));
    }

    private void validatePagination(int page, int perPage) {
        if (page < 1 || perPage < 1 || perPage > 100) {
            throw new IllegalArgumentException("page must be positive and perPage must be between 1 and 100");
        }
    }

    private boolean isVisible(Product product) {
        return product.getModerationStatus() == ProductModerationStatus.APPROVED && Boolean.TRUE.equals(product.getIsActive());
    }

}
