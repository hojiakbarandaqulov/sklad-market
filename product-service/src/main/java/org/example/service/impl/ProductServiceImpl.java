package org.example.service.impl;

import jakarta.transaction.Transactional;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.example.client.CategoryClient;
import org.example.client.CompanyClient;
import org.example.client.FileClient;
import org.example.client.dto.*;
import org.example.document.ProductDocument;
import org.example.dto.ApiResponse;
import org.example.dto.product.*;
import org.example.entity.Product;
import org.example.entity.ProductImage;
import org.example.enums.*;
import org.example.event.ProductCreatedEvent;
import org.example.exp.AppBadException;
import org.example.repository.ProductImageRepository;
import org.example.repository.ProductRepository;
import org.example.service.*;
import org.example.utils.SpringSecurityUtil;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.util.StringUtils;
import org.springframework.web.multipart.MultipartFile;

import java.text.Normalizer;
import java.util.Locale;
import java.util.Map;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.*;
import java.util.stream.Collectors;

@Service
@Slf4j
@RequiredArgsConstructor
public class ProductServiceImpl implements ProductService {
    private static final Set<String> ALLOWED_IMAGE_TYPES = Set.of("image/jpeg", "image/png", "image/webp", "image/jpg");
    private static final Map<Character, String> CYRILLIC_TO_LATIN = Map.ofEntries(
            Map.entry('а', "a"),
            Map.entry('б', "b"),
            Map.entry('в', "v"),
            Map.entry('г', "g"),
            Map.entry('д', "d"),
            Map.entry('е', "e"),
            Map.entry('ё', "yo"),
            Map.entry('ж', "zh"),
            Map.entry('з', "z"),
            Map.entry('и', "i"),
            Map.entry('й', "y"),
            Map.entry('к', "k"),
            Map.entry('л', "l"),
            Map.entry('м', "m"),
            Map.entry('н', "n"),
            Map.entry('о', "o"),
            Map.entry('п', "p"),
            Map.entry('р', "r"),
            Map.entry('с', "s"),
            Map.entry('т', "t"),
            Map.entry('у', "u"),
            Map.entry('ф', "f"),
            Map.entry('х', "x"),
            Map.entry('ц', "ts"),
            Map.entry('ч', "ch"),
            Map.entry('ш', "sh"),
            Map.entry('щ', "shch"),
            Map.entry('ъ', ""),
            Map.entry('ы', "y"),
            Map.entry('ь', ""),
            Map.entry('э', "e"),
            Map.entry('ю', "yu"),
            Map.entry('я', "ya"),

            // O‘zbek kirill harflari
            Map.entry('ў', "o"),
            Map.entry('қ', "q"),
            Map.entry('ғ', "g"),
            Map.entry('ҳ', "h")
    );
    private static final long MAX_FILE_SIZE = 5L * 1024 * 1024;
    private static final int MAX_IMAGES = 12;

    private final ProductRepository productRepository;
    private final ProductImageRepository productImageRepository;
    private final ProductSearchService productSearchService;
    private final CompanyClient companyClient;
    private final CategoryClient categoryClient;
    private final KafkaProducerService kafkaProducerService;
    private final ViewAsyncService viewAsyncService;
    private final ResourceBundleService messageService;
    private final FileClient fileClient;
    private final org.example.client.ControlInventoryClient controlInventoryClient;

    @Value("${app.media.base-url}")
    private String mediaBaseUrl;


    @Transactional
    @Override
    public ProductResponse create(CreateProductRequest request, AppLanguage language) {
        return createCard(request, language, null, true);
    }

    @Override
    @Transactional
    public ProductResponse createForControl(CreateProductRequest request, String key, boolean visible, AppLanguage language) {
        validateCompanyOwnership(request.getCompanyId(), requiredSellerId(language), language);
        // Slug bazada unique: Control'da saqlash uzilib qolsa, qayta urinish avvalgi kartani oladi.
        String slug = "control-" + UUID.nameUUIDFromBytes(
                (request.getCompanyId() + ":" + key).getBytes(java.nio.charset.StandardCharsets.UTF_8));
        Optional<Product> existing = productRepository.findBySlugAndDeletedAtIsNull(slug);
        if (existing.isPresent()) return toResponse(existing.get());
        return createCard(request, language, slug, visible);
    }

    private ProductResponse createCard(CreateProductRequest request, AppLanguage language, String controlSlug, boolean visible) {
        Long sellerId = requiredSellerId(language);
        validateCompanyOwnership(request.getCompanyId(), sellerId, language);
        validateCategory(request.getCategoryId(), language);
        validatePickupBranch(request.getCompanyId(), request.getPickupAvailable(), request.getPickupBranchId(), language);

        Product product = new Product();
        applyCommonFields(product, request, language);
        product.setSellerId(sellerId);
        product.setSlug(controlSlug == null ? generateUniqueSlug(request.getName()) : controlSlug);
        product.setIsActive(visible);
        // Ombor uchun yashirin karta moderatsiya navbatiga tushmaydi.
        product.setModerationStatus(visible ? ProductModerationStatus.PENDING : ProductModerationStatus.ARCHIVED);
        product.setMinProduct(request.getMinProduct());
        product.setWholeSale(request.getWholeSale());
        product.setRetail(request.getRetail());
        product.setPhone(request.getPhone());

        Product saved = productRepository.save(product);

        kafkaProducerService.sendProductCreated(ProductCreatedEvent.builder()
                .productId(saved.getId())
                .companyId(saved.getCompanyId())
                .categoryId(saved.getCategoryId())
                .sellerId(saved.getSellerId())
                .name(saved.getName())

                .slug(saved.getSlug())
                .price(saved.getPrice())
                .currency(saved.getCurrency().name())
                .moderationStatus(saved.getModerationStatus().name())
                .createdAt(saved.getCreatedAt())
                .build());
        productSearchService.index(toDocument(saved));

        return toResponse(saved);
    }

    @Override
    @Transactional
    public ProductResponse updateForControl(Long id, CreateProductRequest request, AppLanguage language) {
        Product product = getOwnedProduct(id, language);
        // Ombor bog'lanishi buzilmasligi uchun kartani boshqa kompaniyaga ko'chirmaymiz.
        if (!Objects.equals(product.getCompanyId(), request.getCompanyId()))
            throw new AppBadException(messageService.getMessage("company.not.owned", language));
        validateCategory(request.getCategoryId(), language);
        validatePickupBranch(request.getCompanyId(), request.getPickupAvailable(), request.getPickupBranchId(), language);
        applyCommonFields(product, request, language);
        product.setMinProduct(request.getMinProduct());
        product.setWholeSale(request.getWholeSale());
        product.setRetail(request.getRetail());
        product.setPhone(request.getPhone());
        // Tahrirlangan tasdiqlangan karta yana moderatsiyadan o'tadi.
        if (product.getModerationStatus() == ProductModerationStatus.REJECTED || product.getModerationStatus() == ProductModerationStatus.APPROVED
                && Boolean.TRUE.equals(product.getIsActive())) {
            product.setModerationStatus(ProductModerationStatus.PENDING);
            product.setRejectReason(null);
        }
        Product saved = productRepository.saveAndFlush(product);
        productSearchService.index(toDocument(saved));
        return toResponse(saved);
    }

    @Override
    @Transactional
    public SaleSettingsResponse updateSaleSettingsForControl(Long id, SaleSettingsPatchRequest request,
                                                            AppLanguage language) {
        if (request.wholeSale() == null && request.retail() == null && request.priceType() == null
                && request.price() == null && request.currency() == null && request.minProduct() == null
                && request.discountPercent() == null && request.showInMarket() == null) {
            throw new AppBadException(messageService.getMessage("product.sale.settings.empty", language));
        }

        Long sellerId = requiredSellerId(language);
        Product product = productRepository.lockForSaleSettings(id)
                .orElseThrow(() -> new AppBadException(messageService.getMessage("product.not.found", language)));
        validateCompanyOwnership(product.getCompanyId(), sellerId, language);

        boolean wholeSale = Objects.requireNonNullElse(request.wholeSale(), Boolean.TRUE.equals(product.getWholeSale()));
        boolean retail = Objects.requireNonNullElse(request.retail(), Boolean.TRUE.equals(product.getRetail()));
        boolean wasVisible = Boolean.TRUE.equals(product.getIsActive());
        boolean visible = Objects.requireNonNullElse(request.showInMarket(), wasVisible);
        PriceType priceType = request.priceType() == null ? product.getPriceType() : request.priceType();
        BigDecimal price = normalizePrice(priceType, request.price() == null ? product.getPrice() : request.price());
        Long minProduct = request.minProduct() == null ? product.getMinProduct() : request.minProduct();
        int discount = Objects.requireNonNullElse(request.discountPercent(), product.getDiscountPercent());

        if (priceType != PriceType.NEGOTIABLE && (price == null || price.signum() <= 0)) {
            throw new AppBadException(messageService.getMessage("product.price.required", language));
        }
        if (priceType == PriceType.NEGOTIABLE && discount > 0) {
            throw new AppBadException(messageService.getMessage("product.sale.settings.discount", language));
        }
        if (visible && !wholeSale && !retail) {
            throw new AppBadException(messageService.getMessage("product.sale.settings.mode", language));
        }
        if (wholeSale && (minProduct == null || minProduct <= 0)) {
            throw new AppBadException(messageService.getMessage("product.sale.settings.minimum", language));
        }

        if (visible != wasVisible) {
            applyControlVisibility(product, visible, language);
        }
        product.setWholeSale(wholeSale);
        product.setRetail(retail);
        product.setPriceType(priceType);
        product.setPrice(price);
        if (request.currency() != null) {
            product.setCurrency(request.currency());
        }
        product.setMinProduct(minProduct);
        product.setDiscountPercent(discount);

        Product saved = productRepository.saveAndFlush(product);
        ProductDocument document = toDocument(saved);
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                try {
                    productSearchService.index(document);
                } catch (RuntimeException ex) {
                    log.error("Failed to index sale settings for product {}", id, ex);
                }
            }
        });
        return new SaleSettingsResponse(saved.getId(), saved.getWholeSale(), saved.getRetail(),
                saved.getPriceType(), saved.getPrice(), saved.getCurrency(), saved.getMinProduct(),
                saved.getDiscountPercent(), saved.getEffectivePrice(), visible, resolveStatus(saved));
    }

    @Override
    @Transactional
    public ProductResponse visibilityForControl(Long id, boolean visible, AppLanguage language) {
        Product product = getOwnedProduct(id, language);
        applyControlVisibility(product, visible, language);

        Product saved = productRepository.saveAndFlush(product);
        productSearchService.index(toDocument(saved));
        return toResponse(saved);
    }

    private void applyControlVisibility(Product product, boolean visible, AppLanguage language) {
        // APPROVED + inactive — administrator bloklagan holat; sotuvchi uni qayta yoqa olmaydi.
        boolean blocked = product.getModerationStatus() == ProductModerationStatus.APPROVED
                && !Boolean.TRUE.equals(product.getIsActive());
        // Eski oqim rad etilgan kartani arxivlagan bo'lsa ham, moderatsiya sababi saqlangan.
        boolean restricted = product.getModerationStatus() == ProductModerationStatus.REJECTED
                || StringUtils.hasText(product.getRejectReason());
        if (visible) {
            if (blocked) {
                throw new AppBadException(messageService.getMessage("product.control.blocked", language));
            }
            if (restricted) {
                throw new AppBadException(messageService.getMessage("product.control.rejected", language));
            }
            product.setModerationStatus(ProductModerationStatus.PENDING);
        } else if (!blocked && !restricted) {
            product.setModerationStatus(ProductModerationStatus.ARCHIVED);
        }
        product.setIsActive(visible);
    }

    @Override
    public List<ProductResponse> cardsForControl(Long companyId, List<Long> ids, AppLanguage language) {
        validateCompanyOwnership(companyId, requiredSellerId(language), language);
        if (ids.size() > 100) throw new AppBadException("At most 100 product IDs are allowed");
        // Sahifadagi kartalar bitta so'rov bilan olinadi; begona kompaniya kartalari qaytarilmaydi.
        return productRepository.findAllById(ids).stream()
                .filter(p -> p.getDeletedAt() == null && companyId.equals(p.getCompanyId()))
                .map(this::toResponse).toList();
    }

    @Transactional
    @Override
    public List<ProductImageResponse> uploadImages(Long productId, List<MultipartFile> files, AppLanguage language) {
        if (files == null || files.isEmpty()) {
            throw new AppBadException(messageService.getMessage("product.image.required", language));
        }

        Product product = getOwnedProduct(productId, language);
        long existingCount = productImageRepository.countByProduct_Id(productId);
        if (existingCount + files.size() > MAX_IMAGES) {
            throw new AppBadException(messageService.getMessage("product.images.limit.exceeded", language));
        }

        int nextSortOrder = productImageRepository.findByProduct_IdOrderBySortOrderAscIdAsc(productId)
                .stream()
                .map(ProductImage::getSortOrder)
                .filter(Objects::nonNull)
                .max(Integer::compareTo)
                .orElse(0) + 1;

        boolean hasPrimary = existingCount > 0;

        for (MultipartFile file : files) {
//            ImageMeta imageMeta = validateAndReadImage(file, language);

            ApiResponse<AttachDto> upload = fileClient.upload(file, language.name());
            AttachInfoDto attachInfo = fileClient.getById(upload.getData().getId());
            if (attachInfo == null || !StringUtils.hasText(attachInfo.getPath())) {
                throw new AppBadException(messageService.getMessage("product.image.not.found", language));
            }
            String path = attachInfo.getPath().trim();
            String objectKey = path.substring(path.lastIndexOf('/') + 1);

            ProductImage image = new ProductImage();
            image.setId(upload.getData().getId());
            image.setProduct(product);
            image.setStorageKey(objectKey);
            image.setSortOrder(nextSortOrder++);
            image.setIsPrimary(!hasPrimary);
            image.setMimeType(file.getContentType());
            image.setFileSize(file.getSize());
//            image.setWidth(imageMeta.width());
//            image.setHeight(imageMeta.height());
            productImageRepository.save(image);
            hasPrimary = true;
        }
        return getImages(productId);
    }

    @Transactional(rollbackOn = Exception.class)
    @Override
    public void setPrimaryImage(Long productId, String imageId, AppLanguage language) {
        getOwnedProduct(productId, language);
        productImageRepository.clearPrimaryByProductId(productId);
        productImageRepository.isPrimary(imageId, productId);
    }

    @Transactional(rollbackOn = Exception.class)
    @Override
    public ApiResponse<Boolean> deleteImage(Long productId, String imageId, AppLanguage language) {
        getOwnedProduct(productId, language);
        ProductImage image = productImageRepository.findByIdAndProduct_Id(imageId, productId)
                .orElseThrow(() -> new AppBadException(messageService.getMessage("product.image.not.found", language)));
        try {
          /*  minioClient.removeObject(
                    RemoveObjectArgs.builder()
                            .bucket(bucketName)
                            .object(imageId)
                            .build()
            );*/
            ApiResponse<Boolean> delete = fileClient.delete(imageId, language.name());
            productImageRepository.delete(image);
            return delete;
        } catch (Exception e) {
            throw new AppBadException(messageService.getMessage("file.delete.failed", language));
        }
    }

    @Override
    public ProductListResponse getMyProducts(Long companyId, ProductModerationStatus status, int page, int perPage, AppLanguage language) {
        Long sellerId = requiredSellerId(language);
        int resolvedPage = normalizePage(page, language);
        int resolvedPerPage = normalizePerPage(perPage, language);
        List<Long> ownedCompanyIds = companyClient.getOwnedCompanyIds(sellerId);
        if (companyId == null) {
            throw new AppBadException(messageService.getMessage("company.not.found", language));
        }
        if (ownedCompanyIds.isEmpty()) {
            return ProductListResponse.builder()
                    .items(List.of())
                    .page(resolvedPage)
                    .perPage(resolvedPerPage)
                    .totalElements(0L)
                    .totalPages(0)
                    .build();
        }

        if (!ownedCompanyIds.contains(companyId)) {
            throw new AppBadException(messageService.getMessage("company.not.owned", language));
        }

        Pageable pageable = PageRequest.of(resolvedPage - 1, resolvedPerPage, Sort.by(Sort.Direction.DESC, "createdAt"));
        Specification<Product> specification = notDeleted();
        specification = specification.and((root, query, cb) -> root.get("companyId").in(List.of(companyId)));

        if (status != null) {
            specification = specification.and((root, query, cb) -> cb.equal(root.get("moderationStatus"), status));
        }

        Page<Product> productPage = productRepository.findAll(specification, pageable);
        return ProductListResponse.builder()
                .items(productPage.getContent().stream().map(this::toResponse).collect(Collectors.toList()))
                .page(resolvedPage)
                .perPage(resolvedPerPage)
                .totalElements(productPage.getTotalElements())
                .totalPages(productPage.getTotalPages())
                .build();
    }

    @Override
    public ProductDetailResponse getPublicDetail(String slug, String sessionId, AppLanguage language) {
        Product product = productRepository.findBySlugAndModerationStatusAndDeletedAtIsNull(slug, ProductModerationStatus.APPROVED)
                .filter(p -> Boolean.TRUE.equals(p.getIsActive()))
                .orElseThrow(() -> new AppBadException(messageService.getMessage("product.not.found", language)));

        CompanySummaryResponse company = companyClient.getSummary(product.getCompanyId());
        CategorySummaryResponse category = categoryClient.getSummary(product.getCategoryId());
        PickupLocationResponse pickupLocation = resolvePickupLocation(product);

        viewAsyncService.logView(product.getId(), SpringSecurityUtil.getProfileId(), sessionId);

        return ProductDetailResponse.builder()
                .id(product.getId())
                .name(product.getName())
                .slug(product.getSlug())
                .shortDescription(product.getShortDescription())
                .description(product.getDescription())
                .priceType(product.getPriceType())
                .price(product.getPrice())
                .currency(product.getCurrency())
                .min(product.getMinProduct())
                .images(getImages(product.getId()))
                .attributes(product.getAttributesJsonb())
                .status(product.getModerationStatus())
                .isPromoted(product.getIsPromoted())
                .viewsCountCache(product.getViewsCountCache())
                .favoritesCountCache(product.getFavoritesCountCache())
                .createdAt(product.getCreatedAt())
                .company(CompanySummary.builder()
                        .id(company.getId())
                        .name(company.getName())
                        .slug(company.getSlug())
                        .logoPath(company.getLogoPath())
                        .build())
                .category(CategorySummary.builder()
                        .id(category.getId())
                        .name(category.getName())
                        .slug(category.getSlug())
                        .build())
                .pickupAvailable(pickupLocation != null)
                .pickupLocation(pickupLocation)
                .similarProducts(productRepository
                        .findTop8ByCategoryIdAndIdNotAndModerationStatusAndIsActiveTrueAndDeletedAtIsNullOrderByCreatedAtDesc(
                                product.getCategoryId(),
                                product.getId(),
                                ProductModerationStatus.APPROVED
                        )
                        .stream()
                        .map(this::toSimilarProduct)
                        .collect(Collectors.toList()))
                .build();
    }

    @Transactional
    @Override
    public ProductResponse update(Long id, UpdateProductRequest request, AppLanguage language) {
        Product product = getOwnedProduct(id, language);
        validateCompanyOwnership(request.getCompanyId(), requiredSellerId(language), language);
        validateCategory(request.getCategoryId(), language);
        validatePickupBranch(request.getCompanyId(), request.getPickupAvailable(), request.getPickupBranchId(), language);

        applyCommonFields(product, request, language);
        product.setSlug(generateUniqueSlug(request.getName()));

        if (product.getModerationStatus() == ProductModerationStatus.REJECTED || product.getModerationStatus() == ProductModerationStatus.APPROVED
                && Boolean.TRUE.equals(product.getIsActive())) {
            product.setModerationStatus(ProductModerationStatus.PENDING);
            product.setRejectReason(null);
        }
        Product save = productRepository.save(product);
        productSearchService.index(toDocument(save));
        return toResponse(save);
    }

    @Transactional
    @Override
    public void publish(Long id, AppLanguage language) {
        Product product = getOwnedProduct(id, language);
        if (product.getModerationStatus() == ProductModerationStatus.PENDING) {
            return;
        }
        if (product.getModerationStatus() != ProductModerationStatus.REJECTED) {
            throw new AppBadException(messageService.getMessage("product.publish.invalid.status", language));
        }
        product.setModerationStatus(ProductModerationStatus.PENDING);
        product.setRejectReason(null);
        productRepository.save(product);
    }

    @Transactional
    @Override
    public void archive(Long id, AppLanguage language) {
        Product product = getOwnedProduct(id, language);
        if (product.getModerationStatus() != ProductModerationStatus.APPROVED) {
            throw new AppBadException(messageService.getMessage("product.archive.only.approved", language));
        }
        product.setModerationStatus(ProductModerationStatus.ARCHIVED);
        product.setIsActive(Boolean.FALSE);
        productRepository.save(product);
        productSearchService.update(toDocument(product));
    }

    @Transactional
    @Override
    public void delete(Long id, AppLanguage language) {
        Product product = productRepository.findByIdAndDeletedAtIsNull(id)
                .orElseThrow(() -> new AppBadException(messageService.getMessage("product.not.found", language)));

        if (!SpringSecurityUtil.hasRole("ADMIN") && !SpringSecurityUtil.hasRole("SUPER_ADMIN")) {
            validateCompanyOwnership(product.getCompanyId(), requiredSellerId(language), language);
        }

        var authentication = org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication();
        if (!(authentication instanceof org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken jwt)) {
            throw new org.springframework.security.access.AccessDeniedException("JWT required");
        }
        Boolean linked;
        try {
            linked = controlInventoryClient.linked(product.getId(), product.getCompanyId(),
                    "Bearer " + jwt.getToken().getTokenValue(), language.name());
        } catch (feign.FeignException exception) {
            throw new org.example.exp.ProductDeletionException(503,
                    messageService.getMessage("product.delete.control.unavailable", language));
        }
        if (linked == null) {
            throw new org.example.exp.ProductDeletionException(503,
                    messageService.getMessage("product.delete.control.unavailable", language));
        }
        if (linked) {
            throw new org.example.exp.ProductDeletionException(409,
                    messageService.getMessage("product.delete.inventory.linked", language));
        }
        product.setDeletedAt(LocalDateTime.now());
        product.setIsActive(Boolean.FALSE);
        productRepository.save(product);
        productSearchService.delete(product.getId());
    }

    @Override
    public ProductListResponse getAllProducts(int page, int perPage, AppLanguage language) {
        int resolvedPage = normalizePage(page, language);
        int resolvedPerPage = normalizePerPage(perPage, language);
        Pageable pageable = PageRequest.of(resolvedPage - 1, resolvedPerPage, Sort.by(Sort.Direction.DESC, "createdAt"));
        // Bu URL ommaviy: ombor uchun yashirilgan va moderatsiyadagi kartalarni chiqarmaymiz.
        Specification<Product> publicCards = notDeleted().and((root, query, cb) -> cb.and(
                cb.equal(root.get("moderationStatus"), ProductModerationStatus.APPROVED),
                cb.isTrue(root.get("isActive"))));
        Page<Product> all = productRepository.findAll(publicCards, pageable);

        return ProductListResponse.builder()
                .items(all.getContent().stream().map(this::toResponse).collect(Collectors.toList()))
                .page(resolvedPage)
                .perPage(resolvedPerPage)
                .totalElements(all.getTotalElements())
                .totalPages(all.getTotalPages())
                .build();
    }

    @Override
    public Optional<Product> findByIdAndDeletedAtIsNull(Long productId) {
        return productRepository.findByIdAndDeletedAtIsNull(productId);
    }

    @Override
    public Optional<ProductImage> findFirstByProduct_IdAndIsPrimaryTrueOrderByCreatedDateDesc(Long productId) {
        return productImageRepository.findFirstByProduct_IdAndIsPrimaryTrueOrderByCreatedDateDesc(productId);
    }

    @Override
    public Long countByModerationStatusAndDeletedAtIsNull(ProductModerationStatus productModerationStatus) {
        return productRepository.countByModerationStatusAndDeletedAtIsNull(productModerationStatus);
    }

    private ProductDocument toDocument(Product product) {
        String primaryImageUrl = productImageRepository
                .findByProduct_IdOrderBySortOrderAscIdAsc(product.getId())
                .stream()
                .filter(img -> Boolean.TRUE.equals(img.getIsPrimary()))
                .findFirst()
                .map(img -> mediaBaseUrl + img.getStorageKey())
                .orElse(null);

        return ProductDocument.builder()
                .id(product.getId().toString())
                .name(product.getName())
                .shortDescription(product.getShortDescription())
                .slug(product.getSlug())
                .price(product.getPrice())
                .currency(product.getCurrency().name())
                .moderationStatus(product.getModerationStatus().name())
                .isActive(product.getIsActive())
                .primaryImageUrl(primaryImageUrl)
                .build();
    }

    @Override
    public List<Long> matchingControlCardsBySaleStatus(Long companyId, SaleStatus saleStatus, AppLanguage language) {
        Objects.requireNonNull(saleStatus, "saleStatus");
        validateCompanyOwnership(companyId, requiredSellerId(language), language);
        Specification<Product> spec = (root, query, cb) -> {
            var salePredicate = saleStatus == SaleStatus.ON_SALE
                    ? cb.and(cb.isTrue(root.get("isActive")),
                    cb.equal(root.get("moderationStatus"), ProductModerationStatus.APPROVED))
                    : cb.or(cb.isFalse(root.get("isActive")), cb.isNull(root.get("isActive")),
                    cb.notEqual(root.get("moderationStatus"), ProductModerationStatus.APPROVED),
                    cb.isNull(root.get("moderationStatus")));
            return cb.and(cb.equal(root.get("companyId"), companyId),
                    cb.isNull(root.get("deletedAt")), salePredicate);
        };
        return productRepository.findAll(spec).stream().map(Product::getId).toList();
    }

    @Override
    public List<Long> matchingControlCards(Long companyId, String q, Long categoryId, AppLanguage language) {
        validateCompanyOwnership(companyId, requiredSellerId(language), language);
        Specification<Product> spec = (root, query, cb) -> cb.and(
                cb.equal(root.get("companyId"), companyId), cb.isNull(root.get("deletedAt")));
        if (categoryId != null) spec = spec.and((root, query, cb) -> cb.equal(root.get("categoryId"), categoryId));
        if (StringUtils.hasText(q)) {
            String text = q.strip().toLowerCase(Locale.ROOT)
                    .replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
            spec = spec.and((root, query, cb) -> cb.like(cb.lower(root.get("name")), "%" + text + "%", '\\'));
        }
        return productRepository.findAll(spec).stream().map(Product::getId).toList();
    }

    private BigDecimal normalizePrice(PriceType priceType, BigDecimal price) {
        if (priceType == PriceType.NEGOTIABLE) {
            return null;
        }
        return price;
    }

    private void validateCompanyOwnership(Long companyId, Long sellerId, AppLanguage language) {
        CompanyOwnershipResponse response = companyClient.checkOwnership(companyId, sellerId);
        if (!response.isExists()) {
            throw new AppBadException(messageService.getMessage("company.not.found", language));
        }
        if (!response.isOwner()) {
            throw new AppBadException(messageService.getMessage("company.not.owned", language));
        }
        if (!response.isActive()) {
            throw new AppBadException(messageService.getMessage("company.not.active", language));
        }

    }

    private void validatePickupBranch(Long companyId,
                                      Boolean pickupAvailable,
                                      Long pickupBranchId,
                                      AppLanguage language) {
        if (!Boolean.TRUE.equals(pickupAvailable)) {
            return;
        }
        if (pickupBranchId == null) {
            throw new AppBadException(messageService.getMessage("pickup.branch.required", language));
        }

        CompanyBranchSummaryResponse branch = companyClient.getBranch(companyId, pickupBranchId);
        if (branch == null || !branch.isExists() || !companyId.equals(branch.getCompanyId())) {
            throw new AppBadException(messageService.getMessage("pickup.branch.not.found", language));
        }
        if (!StringUtils.hasText(branch.getLat()) || !StringUtils.hasText(branch.getLng())) {
            throw new AppBadException(messageService.getMessage("pickup.branch.location.required", language));
        }
    }

    private PickupLocationResponse resolvePickupLocation(Product product) {
        if (!Boolean.TRUE.equals(product.getPickupAvailable()) || product.getPickupBranchId() == null) {
            return null;
        }

        CompanyBranchSummaryResponse branch = companyClient.getBranch(product.getCompanyId(), product.getPickupBranchId());
        if (branch == null
                || !branch.isExists()
                || !product.getCompanyId().equals(branch.getCompanyId())
                || !StringUtils.hasText(branch.getLat())
                || !StringUtils.hasText(branch.getLng())) {
            return null;
        }

        return PickupLocationResponse.builder()
                .branchId(branch.getId())
                .name(branch.getName())
                .address(branch.getAddress())
                .phone(branch.getPhone())
                .lat(branch.getLat())
                .lng(branch.getLng())
                .build();
    }

    private void validateCategory(Long categoryId, AppLanguage language) {
        CategoryValidationResponse response = categoryClient.validate(categoryId);
        if (!response.isExists()) {
            throw new AppBadException(messageService.getMessage("category.not.found", language));
        }
        if (!response.isActive()) {
            throw new AppBadException(messageService.getMessage("category.inactive", language));
        }
    }

    private Product getOwnedProduct(Long productId, AppLanguage language) {
        Product product = productRepository.findByIdAndDeletedAtIsNull(productId)
                .orElseThrow(() -> new AppBadException(messageService.getMessage("product.not.found", language)));
        validateCompanyOwnership(product.getCompanyId(), requiredSellerId(language), language);
        return product;
    }

    private Long requiredSellerId(AppLanguage language) {
        Long sellerId = SpringSecurityUtil.getProfileId();
        if (sellerId == null) {
            throw new AppBadException(messageService.getMessage("seller.profile.not.found", language));
        }
        return sellerId;
    }

    private void applyCommonFields(Product product, CreateProductRequest request, AppLanguage language) {
        product.setCompanyId(request.getCompanyId());
        product.setCategoryId(request.getCategoryId());
        product.setName(request.getName());
        product.setShortDescription(request.getShortDescription());
        product.setDescription(request.getDescription());
        product.setPriceType(request.getPriceType());
        product.setPrice(normalizePrice(request.getPriceType(), request.getPrice()));
        product.setCurrency(request.getCurrency());
        product.setPickupAvailable(Boolean.TRUE.equals(request.getPickupAvailable()));
        product.setPickupBranchId(Boolean.TRUE.equals(request.getPickupAvailable()) ? request.getPickupBranchId() : null);
        product.setAttributesJsonb(normalizeAttributes(request.getAttributes()));
    }

    private void applyCommonFields(Product product, UpdateProductRequest request, AppLanguage language) {
        product.setCompanyId(request.getCompanyId());
        product.setCategoryId(request.getCategoryId());
        product.setName(request.getName());
        product.setShortDescription(request.getShortDescription());
        product.setDescription(request.getDescription());
        product.setPriceType(request.getPriceType());
        product.setWholeSale(request.getWholeSale());
        product.setMinProduct(request.getMinProduct());
        product.setRetail(request.getRetail());
        product.setPrice(normalizePrice(request.getPriceType(), request.getPrice()));
        product.setCurrency(request.getCurrency());
        product.setPickupAvailable(Boolean.TRUE.equals(request.getPickupAvailable()));
        product.setPickupBranchId(Boolean.TRUE.equals(request.getPickupAvailable()) ? request.getPickupBranchId() : null);
        product.setAttributesJsonb(normalizeAttributes(request.getAttributes()));
    }

   /* private ImageMeta validateAndReadImage(MultipartFile file, AppLanguage language) {
        if (file.isEmpty()) {
            throw new AppBadException(messageService.getMessage("file.empty", language));
        }
        if (file.getSize() > MAX_FILE_SIZE) {
            throw new AppBadException(messageService.getMessage("image.size.exceeded", language));
        }
        if (!ALLOWED_IMAGE_TYPES.contains(file.getContentType())) {
            throw new AppBadException(messageService.getMessage("image.type.invalid", language));
        }
        try {
            BufferedImage bufferedImage = ImageIO.read(file.getInputStream());
            if (bufferedImage == null) {
                throw new AppBadException(messageService.getMessage("image.invalid", language));
            }

            return new ImageMeta(bufferedImage.getWidth(), bufferedImage.getHeight());
        } catch (IOException e) {
            throw new AppBadException(messageService.getMessage("image.read.failed", language));
        }
    }*/

    private record ImageMeta(int width, int height) {

    }

/*
    private String generateStorageKey(Long productId, String originalFilename) {
        String cleanName = StringUtils.hasText(originalFilename) ? originalFilename.replaceAll("\\s+", "-") : "image";
        return "products/" + productId + "/" + UUID.randomUUID() + "-" + cleanName;
    }
*/

    private List<ProductImageResponse> getImages(Long productId) {
        return productImageRepository.findByProduct_IdOrderBySortOrderAscIdAsc(productId)
                .stream()
                .map(this::toImageResponse)
                .collect(Collectors.toList());
    }

    private ProductImageResponse toImageResponse(ProductImage image) {
        String originalUrl = mediaBaseUrl + image.getStorageKey();
        return ProductImageResponse.builder()
                .id(image.getId())
                .url(originalUrl)
                .thumbnailUrls(Map.of(
                        "320", originalUrl + "?w=320",
                        "640", originalUrl + "?w=640",
                        "960", originalUrl + "?w=960"
                ))
                .isPrimary(image.getIsPrimary())
                .build();
    }

    private SimilarProductResponse toSimilarProduct(Product product) {
        List<ProductImage> images = productImageRepository
                .findByProduct_IdOrderBySortOrderAscIdAsc(product.getId());

        String primaryImage = null;
        for (ProductImage image : images) {
            if (Boolean.TRUE.equals(image.getIsPrimary())) {
                primaryImage = mediaBaseUrl + image.getStorageKey();
                break;
            }
        }
        return SimilarProductResponse.builder()
                .id(product.getId())
                .name(product.getName())
                .slug(product.getSlug())
                .price(product.getPrice())
                .currency(product.getCurrency())
                .isPromoted(product.getIsPromoted())
                .primaryImage(primaryImage)
                .build();
    }

    private Specification<Product> notDeleted() {
        return (root, query, cb) -> cb.isNull(root.get("deletedAt"));
    }

    private Map<String, Object> normalizeAttributes(Map<String, Object> attributes) {
        return attributes == null ? new HashMap<>() : new HashMap<>(attributes);
    }

    private int normalizePage(int page, AppLanguage language) {
        if (page < 1) {
            throw new AppBadException(messageService.getMessage("page.invalid", language));
        }
        return page;
    }

    private int normalizePerPage(int perPage, AppLanguage language) {
        if (perPage < 1 || perPage > 100) {
            throw new AppBadException(messageService.getMessage("per.page.invalid", language));
        }
        return perPage;
    }

    @Override
    public ProductResponse toResponse(Product product) {
        ProductResponse response = new ProductResponse();
        response.setId(product.getId());
        response.setSellerId(product.getSellerId());
        response.setCompanyId(product.getCompanyId());
        response.setCategoryId(product.getCategoryId());
        response.setName(product.getName());
        response.setSlug(product.getSlug());
        response.setPhone(product.getPhone());
        response.setShortDescription(product.getShortDescription());
        response.setDescription(product.getDescription());
        response.setPriceType(product.getPriceType());
        response.setPrice(product.getPrice());
        response.setDiscountPercent(product.getPriceType() == PriceType.NEGOTIABLE ? 0 : product.getDiscountPercent());
        response.setEffectivePrice(product.getEffectivePrice());
        response.setWholeSale(product.getWholeSale());
        response.setRetail(product.getRetail());
        response.setCurrency(product.getCurrency());
        response.setMinProduct(product.getMinProduct());
        response.setPickupAvailable(Boolean.TRUE.equals(product.getPickupAvailable()));
        response.setPickupBranchId(product.getPickupBranchId());
        response.setStatus(resolveStatus(product));
        response.setAttributes(product.getAttributesJsonb());
        response.setIsActive(product.getIsActive());
        response.setIsPromoted(product.getIsPromoted());
        response.setPromotedUntil(product.getPromotedUntil());
        response.setRejectReason(product.getRejectReason());
        response.setViewsCountCache(product.getViewsCountCache());
        response.setFavoritesCountCache(product.getFavoritesCountCache());
        response.setCreatedAt(product.getCreatedAt());
        response.setImages(getImages(product.getId()));
        return response;
    }

    @Override
    public ProductResponse getById(Long id, AppLanguage language) {
        Optional<Product> byId = productRepository.findById(id);
        if (byId.isEmpty()) {
            throw new AppBadException(messageService.getMessage("product.notFound", language));
        }
        return toResponse(byId.get());
    }

    @Override
    public Page<Product> findByCompanyIdAndCategoryIdAndModerationStatusAndIsActiveTrueAndDeletedAtIsNullOrderByCreatedAtDesc(Long companyId, Long categoryId, ProductModerationStatus productModerationStatus, PageRequest createdAt) {
        return productRepository.findByCompanyIdAndCategoryIdAndModerationStatusAndIsActiveTrueAndDeletedAtIsNullOrderByCreatedAtDesc(companyId, categoryId, productModerationStatus, createdAt);
    }

    private ProductModerationStatus resolveStatus(Product product) {
        return product.getModerationStatus() == null ? ProductModerationStatus.PENDING : product.getModerationStatus();
    }

    private String transliterate(String value) {
        String lowerCase = value.toLowerCase(Locale.ROOT);
        StringBuilder result = new StringBuilder();

        for (int i = 0; i < lowerCase.length(); i++) {
            char character = lowerCase.charAt(i);
            String replacement = CYRILLIC_TO_LATIN.get(character);

            if (replacement != null) {
                result.append(replacement);
            } else {
                result.append(character);
            }
        }

        return result.toString();
    }

    private String slugify(String value) {
        if (!StringUtils.hasText(value)) {
            return "product";
        }

        String transliterated = transliterate(value)
                // O‘zbekcha o‘, g‘ kabi harflardagi apostroflarni olib tashlaydi
                .replaceAll("[‘’'`ʻʼ]", "");

        String normalized = Normalizer.normalize(
                        transliterated,
                        Normalizer.Form.NFD
                )
                .replaceAll("\\p{M}+", "");

        String slug = normalized
                .toLowerCase(Locale.ROOT)
                .replaceAll("[^a-z0-9]+", "-")
                .replaceAll("^-+|-+$", "");

        if (slug.length() > 180) {
            slug = slug.substring(0, 180)
                    .replaceAll("-+$", "");
        }

        return StringUtils.hasText(slug) ? slug : "product";
    }

    private String generateUniqueSlug(String name) {
        String base = slugify(name);

        String uniquePart = UUID.randomUUID()
                .toString()
                .replace("-", "")
                .substring(0, 12);

        return base + "-" + uniquePart;
    }

    /*private void fillProduct(Product product, org.example.dto.CreateProductRequest request) {
        product.setCompanyId(request.getCompanyId());
        product.setCategoryId(request.getCategoryId());
        product.setName(request.getName());
        product.setShortDescription(request.getShortDescription());
        product.setDescription(request.getDescription());
        product.setPriceType(request.getPriceType());
        product.setPrice(request.getPrice());
        product.setCurrency(Currency.valueOf(request.getCurrency().name()));
        product.setRegionId(request.getRegionId());
        product.setDistrictId(request.getDistrictId());
        product.setAttributesJsonb(ServiceHelper.writeAttributes(request.getAttributes()));
    }*/
}
