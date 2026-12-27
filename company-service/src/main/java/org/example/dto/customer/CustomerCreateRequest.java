package org.example.dto.customer;

import jakarta.validation.constraints.*;
import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
@com.fasterxml.jackson.annotation.JsonIgnoreProperties("customerType")
public class CustomerCreateRequest {
    @NotNull @Positive
    private Long companyId;

    @Positive
    private Long leadId;

    @NotBlank @Size(max = 255)
    private String name;

    @Size(max = 32)
    private String stir;

    @NotBlank @Size(max = 100)
    private String contractNumber;

    @Size(max = 30)
    @Pattern(regexp = "^$|^\\+?[0-9 ()-]{7,30}$", message = "Telefon raqami noto'g'ri")
    private String phone;

    @Min(1) @Max(3650)
    private Integer paymentTermDays;
}
