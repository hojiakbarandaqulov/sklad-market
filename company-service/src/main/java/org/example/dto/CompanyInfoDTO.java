package org.example.dto;

import lombok.Getter;
import lombok.Setter;
import org.example.enums.VerificationStatus;

import java.time.LocalDate;

@Getter
@Setter
public class CompanyInfoDTO extends CompanyProfileFields {

    private Long id;
    private String name;
    private String slug;
    private String logoUrl;
    private Long productCount;
    private String stir;
    private String shortDescription;
    private String description;
    private String phonePrimary;
    private String phoneSecondary;
    private String website;
    private String address;
    private String lat;
    private String lng;
    private VerificationStatus verificationStatus;
    private Boolean isBlocked;
    private LocalDate companyCreatedDate;
}
