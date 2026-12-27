package org.example.repository;

import jakarta.persistence.LockModeType;
import org.example.dto.PagedResponse;
import org.example.dto.product.ProductResponse;
import org.example.entity.Product;
import org.example.enums.PriceType;
import org.example.enums.ProductModerationStatus;
import org.jetbrains.annotations.NotNull;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;

public interface ProductRepository extends JpaRepository<Product, Long>, JpaSpecificationExecutor<Product> {
    Optional<Product> findBySlugAndDeletedAtIsNull(String slug);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from Product p where p.id = :id and p.deletedAt is null")
    Optional<Product> lockForSaleSettings(@Param("id") Long id);

   /* @Query("select p from Product  p " +
            "where p.discountPercent > 0 " +
            "and p.moderationStatus=?1 " +
            "and p.isActive = true " +
            "and p.priceType = ?2 " +
            "and p.deletedAt is null ")
    Page<Product> discountProduct(ProductModerationStatus productModerationStatus, PriceType priceType, Pageable pageable);*/

    interface CompanyProductCount {
        Long getCompanyId();

        Long getProductCount();
    }

    @Query("select p.companyId as companyId, count(p) as productCount from Product p " +
            "where p.companyId in :companyIds and p.moderationStatus = :status " +
            "and p.isActive = true and p.deletedAt is null group by p.companyId")
    List<CompanyProductCount> countPublicProductsByCompany(
            @Param("companyIds") List<Long> companyIds,
            @Param("status") ProductModerationStatus status);

    @Query("""
            select new org.example.dto.CategoryCountResponse(p.categoryId, count(p.id))
            from Product p
            where p.deletedAt is null
              and p.moderationStatus = :status
              and p.isActive = true
              and p.categoryId is not null
            group by p.categoryId
            """)
    List<org.example.dto.CategoryCountResponse> countVisibleProductsByCategory(@Param("status") ProductModerationStatus status);

    long countByModerationStatusAndDeletedAtIsNull(ProductModerationStatus moderationStatus);

    Optional<Product> findByIdAndDeletedAtIsNull(Long id);

    Optional<Product> findByIdAndModerationStatusAndIsActiveTrueAndDeletedAtIsNull(
            Long id,
            ProductModerationStatus moderationStatus
    );

    boolean existsBySlug(String slug);

    List<Product> findTop8ByCategoryIdAndIdNotAndModerationStatusAndIsActiveTrueAndDeletedAtIsNullOrderByCreatedAtDesc(
            Long categoryId,
            Long productId,
            ProductModerationStatus moderationStatus
    );

    @Query("SELECT p FROM Product p " +
            "JOIN Favorite f ON f.productId = p.id " +
            "WHERE f.userId = :userId " +
            "AND f.isActive = true " +
            "AND p.isActive = true ")
    Page<Product> findActiveFavoriteProducts(@Param("userId") Long userId, Pageable pageable);

    List<Product> findTop8ByModerationStatusAndIsActiveTrueAndDeletedAtIsNullOrderByCreatedAtDesc(ProductModerationStatus moderationStatus);

    List<Product> findTop8ByModerationStatusAndIsActiveTrueAndIsPromotedTrueAndDeletedAtIsNullOrderByCreatedAtDesc(ProductModerationStatus moderationStatus);


    @NotNull
    Page<Product> findAll(Specification<Product> specification, @NotNull Pageable pageable);

    Optional<Product> findByIdAndIsActiveTrue(Long productId);


    Optional<Product> findBySlugAndModerationStatusAndDeletedAtIsNull(String slug, ProductModerationStatus productModerationStatus);

    Page<Product> findByModerationStatusAndIsActiveTrueAndDeletedAtIsNullOrderByIsPromotedDescViewsCountCacheDesc(ProductModerationStatus moderationStatus, Pageable pageable);

    Page<Product> findByCompanyIdAndModerationStatusAndIsActiveTrueAndDeletedAtIsNullOrderByCreatedAtDesc(
            Long companyId,
            ProductModerationStatus moderationStatus,
            Pageable pageable
    );

    long countByCompanyIdInAndModerationStatusAndIsActiveTrueAndDeletedAtIsNull(
            List<Long> companyIds,
            ProductModerationStatus moderationStatus
    );

    @Query("""
            select coalesce(sum(p.viewsCountCache), 0)
            from Product p
            where p.companyId in :companyIds
              and p.moderationStatus = :status
              and p.isActive = true
              and p.deletedAt is null
            """)
    Long sumViewsCountByCompanyIds(@Param("companyIds") List<Long> companyIds,
                                   @Param("status") ProductModerationStatus status);

    @Query("""
            select coalesce(sum(p.favoritesCountCache), 0)
            from Product p
            where p.companyId in :companyIds
              and p.moderationStatus = :status
              and p.isActive = true
              and p.deletedAt is null
            """)
    Long sumFavoritesCountByCompanyIds(@Param("companyIds") List<Long> companyIds,
                                       @Param("status") ProductModerationStatus status);

    Page<Product> findByCompanyIdInAndModerationStatusAndIsActiveTrueAndDeletedAtIsNull(
            List<Long> companyIds,
            ProductModerationStatus moderationStatus,
            Pageable pageable
    );

    Page<Product> findByCompanyIdAndCategoryIdAndModerationStatusAndIsActiveTrueAndDeletedAtIsNullOrderByCreatedAtDesc(Long companyId, Long categoryId, ProductModerationStatus productModerationStatus, PageRequest createdAt);


    Page<Product> findByDeletedAtIsNull(Pageable pageable);

    @Query("SELECT p FROM Product p WHERE p.wholeSale=:wholeSale AND p.retail=:retail")
    Page<Product> findBySaleTypeAndDeletedAtIsNull(@Param("wholeSale") Boolean wholeSale, @Param("retail") Boolean retail, PageRequest pagable);

    @Query("SELECT p FROM Product p WHERE p.price BETWEEN ?1 AND ?2 AND p.deletedAt is null ")
    Page<Product> findByPrice(BigDecimal fromPrice, BigDecimal toPrice, Pageable pageable);

    Page<Product> findAllByCompanyIdAndDeletedAtIsNull(Long companyId, Pageable pageable);
}
