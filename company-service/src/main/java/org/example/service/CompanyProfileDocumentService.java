package org.example.service;

import org.example.dto.CompanyProfileDocumentRequest;
import org.example.dto.CompanyProfileDocumentResponse;
import org.example.enums.AppLanguage;
import org.springframework.http.ResponseEntity;
import org.springframework.web.multipart.MultipartFile;
import java.util.List;

public interface CompanyProfileDocumentService {
    CompanyProfileDocumentResponse upload(Long companyId, CompanyProfileDocumentRequest request,
                                          MultipartFile file, AppLanguage language);
    List<CompanyProfileDocumentResponse> listOwned(Long companyId, AppLanguage language);
    List<CompanyProfileDocumentResponse> listPublic(String slug, AppLanguage language);
    void delete(Long companyId, Long documentId, AppLanguage language);
    ResponseEntity<byte[]> downloadOwned(Long companyId, Long documentId, AppLanguage language);
    ResponseEntity<byte[]> downloadPublic(String slug, Long documentId, AppLanguage language);
}
