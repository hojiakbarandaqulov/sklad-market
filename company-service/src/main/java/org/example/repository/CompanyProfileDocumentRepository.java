package org.example.repository;

import org.example.entity.CompanyProfileDocument;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;
import java.util.Optional;

public interface CompanyProfileDocumentRepository extends JpaRepository<CompanyProfileDocument, Long> {
    List<CompanyProfileDocument> findAllByCompanyIdAndDeletedFalseOrderByCreatedDateDescIdDesc(Long companyId);
    Optional<CompanyProfileDocument> findByIdAndCompanyIdAndDeletedFalse(Long id, Long companyId);
    long countByCompanyIdAndDeletedFalse(Long companyId);
}
