package org.example.dto;

import lombok.Getter;
import lombok.Setter;
import org.example.enums.CompanyType;

import java.math.BigDecimal;

@Getter
@Setter
public class CompanyProfileFields {
    private Long regionId;
    private CompanyType companyType;
    private BigDecimal annualCapacity;
    private BigDecimal actualAnnualOutput;
    private String capacityUnit;
    private Integer capacityDataYear;
    private String capacityNote;
}
