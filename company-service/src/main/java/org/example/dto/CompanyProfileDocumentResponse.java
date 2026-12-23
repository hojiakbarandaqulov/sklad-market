package org.example.dto;

import lombok.Getter;
import lombok.Setter;
import org.example.enums.ProfileDocumentType;
import java.time.LocalDateTime;

@Getter
@Setter
public class CompanyProfileDocumentResponse {
    private Long id;
    private Long companyId;
    private String title;
    private ProfileDocumentType documentType;
    private String fileName;
    private String contentType;
    private Long sizeBytes;
    private String downloadUrl;
    private LocalDateTime createdAt;
}
