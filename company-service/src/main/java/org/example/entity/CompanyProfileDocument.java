package org.example.entity;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;
import org.example.entity.base.BaseEntity;
import org.example.enums.ProfileDocumentType;

@Getter
@Setter
@Entity
@Table(name = "company_profile_document")
public class CompanyProfileDocument extends BaseEntity {
    @Column(nullable = false)
    private Long companyId;
    @Column(nullable = false, length = 200)
    private String title;
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private ProfileDocumentType documentType;
    @Column(nullable = false)
    private String attachId;
    @Column(nullable = false)
    private String fileName;
    @Column(nullable = false, length = 100)
    private String contentType;
    @Column(nullable = false)
    private Long sizeBytes;
}
