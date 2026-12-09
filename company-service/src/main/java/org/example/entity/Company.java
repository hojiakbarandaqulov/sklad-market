package org.example.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import lombok.Getter;
import lombok.Setter;
import org.example.entity.base.BaseEntity;
import org.example.enums.CompanyType;
import org.example.enums.VerificationStatus;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

@Getter
@Setter
@Entity
public class Company extends BaseEntity {
    @Column(nullable = false)
    private Long ownerUserId;

    @Column(nullable = false)
    private String name;

    @Column(unique = true)
    private String slug;

    @Column(columnDefinition = "TEXT")
    private String shortDescription;

    @Column(columnDefinition = "TEXT")
    private String description;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private CompanyType type;

    private String logoPath;

    private String coverUrl;

    @Column(unique = true)
    private String stir;

    private String phonePrimary;

    private String phoneSecondary;

    private String website;

    private Long regionId;

    @Column(precision = 25, scale = 6)
    private BigDecimal annualCapacity;

    @Column(precision = 25, scale = 6)
    private BigDecimal actualAnnualOutput;

    @Column(length = 64)
    private String capacityUnit;

    private Integer capacityDataYear;

    @Column(length = 2000)
    private String capacityNote;

    private String address;

    private LocalDate companyCreatedDate;

    private String lat;
    private String lng;

    @Enumerated(EnumType.STRING)
    private VerificationStatus verificationStatus = VerificationStatus.DRAFT;

    private LocalDateTime verifiedAt;

    private String rejectReason;

    private Boolean isBlocked = false;

    private LocalDateTime deletedAt;
}
