package org.example.dto;

import com.fasterxml.jackson.annotation.JsonSetter;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.EnumSet;

@Getter
@Setter
public class CompanyRequestDTO {
    @NotBlank(message = "name required")
    private String name;

    private String shortDescription;
    private String description;

    @NotBlank(message = "stir required")
    private String stir;

    @NotBlank(message = "phonePrimary required")
    private String phonePrimary;

    private String phoneSecondary;
    private String website;

    @NotNull(message = "companyCreatedDate required")
    private LocalDate companyCreatedDate;

    @NotNull(message = "regionId required")
    private Long regionId;

    @NotBlank(message = "address required")
    private String address;

    @NotBlank(message = "lng required")
    private String lng;

    @NotBlank(message = "lat required")
    private String lat;

    @PositiveOrZero
    @Digits(integer = 19, fraction = 6)
    private BigDecimal annualCapacity;

    @PositiveOrZero
    @Digits(integer = 19, fraction = 6)
    private BigDecimal actualAnnualOutput;

    @Size(max = 64)
    private String capacityUnit;

    @Min(1)
    @Max(9999)
    private Integer capacityDataYear;

    @Size(max = 2000)
    private String capacityNote;

    // Yuborilmagan qiymat saqlanadi, aniq yuborilgan null esa maydonni tozalaydi.
    @Getter(AccessLevel.NONE)
    private final EnumSet<ProductionField> suppliedFields = EnumSet.noneOf(ProductionField.class);

    public enum ProductionField {
        ANNUAL_CAPACITY, ACTUAL_ANNUAL_OUTPUT, CAPACITY_UNIT, CAPACITY_DATA_YEAR, CAPACITY_NOTE
    }

    public boolean hasProductionField(ProductionField field) {
        return suppliedFields.contains(field);
    }

    @JsonSetter
    public void setAnnualCapacity(BigDecimal annualCapacity) {
        this.annualCapacity = annualCapacity;
        suppliedFields.add(ProductionField.ANNUAL_CAPACITY);
    }

    @JsonSetter
    public void setActualAnnualOutput(BigDecimal actualAnnualOutput) {
        this.actualAnnualOutput = actualAnnualOutput;
        suppliedFields.add(ProductionField.ACTUAL_ANNUAL_OUTPUT);
    }

    @JsonSetter
    public void setCapacityUnit(String capacityUnit) {
        this.capacityUnit = capacityUnit;
        suppliedFields.add(ProductionField.CAPACITY_UNIT);
    }

    @JsonSetter
    public void setCapacityDataYear(Integer capacityDataYear) {
        this.capacityDataYear = capacityDataYear;
        suppliedFields.add(ProductionField.CAPACITY_DATA_YEAR);
    }

    @JsonSetter
    public void setCapacityNote(String capacityNote) {
        this.capacityNote = capacityNote;
        suppliedFields.add(ProductionField.CAPACITY_NOTE);
    }
}
