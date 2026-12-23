package org.example.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Getter;
import lombok.Setter;
import org.example.enums.ProfileDocumentType;

@Getter
@Setter
public class CompanyProfileDocumentRequest {
    @NotBlank
    @Size(max = 200)
    private String title;
    @NotNull
    private ProfileDocumentType documentType;
}
