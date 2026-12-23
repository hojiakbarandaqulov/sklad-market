package org.example.service.impl;

import feign.FeignException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.example.config.internal.FileClient;
import org.example.dto.*;
import org.example.dto.attach.AttachDto;
import org.example.entity.Company;
import org.example.entity.CompanyProfileDocument;
import org.example.enums.AppLanguage;
import org.example.enums.VerificationStatus;
import org.example.exp.CompanyProfileDocumentException;
import org.example.repository.CompanyProfileDocumentRepository;
import org.example.repository.CompanyRepository;
import org.example.service.CompanyProfileDocumentService;
import org.example.service.ResourceBundleService;
import org.example.utils.SpringSecurityUtil;
import org.springframework.http.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.multipart.MultipartFile;
import java.nio.charset.StandardCharsets;
import java.util.*;

@Slf4j
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class CompanyProfileDocumentServiceImpl implements CompanyProfileDocumentService {
    private static final long MAX_FILE_BYTES = 2 * 1024 * 1024;
    private static final int MAX_DOCUMENTS = 20;
    private static final Map<String, String> FILE_TYPES = Map.of(
            "pdf", "application/pdf", "jpg", "image/jpeg", "jpeg", "image/jpeg",
            "png", "image/png", "webp", "image/webp", "doc", "application/msword",
            "docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document");
    private final CompanyRepository companies;
    private final CompanyProfileDocumentRepository documents;
    private final FileClient files;
    private final ResourceBundleService messages;

    @Override
    @Transactional
    public CompanyProfileDocumentResponse upload(Long companyId, CompanyProfileDocumentRequest request,
                                                 MultipartFile file, AppLanguage language) {
        // Bitta kompaniya uchun parallel yuklashlar ham limitdan oshmasin.
        Company company = companies.findForMembershipUpdate(companyId)
                .orElseThrow(() -> error(404, "company.not.found", language));
        requireOwner(company, language);
        if (documents.countByCompanyIdAndDeletedFalse(companyId) >= MAX_DOCUMENTS) {
            throw error(409, "limit", language);
        }
        if (file == null || file.isEmpty()) throw error(400, "file.empty", language);
        if (file.getSize() > MAX_FILE_BYTES) throw error(413, "file.too.large", language);
        String name = Objects.toString(file.getOriginalFilename(), "").replace('\\', '/');
        name = name.substring(name.lastIndexOf('/') + 1).replaceAll("[\\p{Cntrl}]", "_");
        int dot = name.lastIndexOf('.');
        String type = dot < 1 ? null : FILE_TYPES.get(name.substring(dot + 1).toLowerCase(Locale.ROOT));
        if (type == null || name.length() > 255) throw error(400, "file.unsupported", language);

        ApiResponse<AttachDto> uploaded;
        try {
            uploaded = files.upload(file, language.name());
        } catch (FeignException ex) {
            throw error(ex.status() == 400 ? 400 : ex.status() == 413 ? 413 : 502, "file.upload.failed", language);
        }
        if (uploaded == null || !Boolean.TRUE.equals(uploaded.getSuccess()) || uploaded.getData() == null
                || uploaded.getData().getId() == null || uploaded.getData().getId().isBlank()) {
            throw error(502, "file.upload.failed", language);
        }
        String attachId = uploaded.getData().getId();
        // Fayl tashqi servisda saqlanadi. DB rollback bo'lsa, yangi fayl tozalanadi.
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCompletion(int status) {
                if (status == STATUS_ROLLED_BACK) deleteFile(attachId, language);
            }
        });
        CompanyProfileDocument document = new CompanyProfileDocument();
        document.setCompanyId(companyId);
        document.setTitle(request.getTitle().strip());
        document.setDocumentType(request.getDocumentType());
        document.setAttachId(attachId);
        document.setFileName(name);
        document.setContentType(type);
        document.setSizeBytes(file.getSize());
        return response(documents.saveAndFlush(document), ownerPath(companyId));
    }

    @Override
    public List<CompanyProfileDocumentResponse> listOwned(Long companyId, AppLanguage language) {
        ownedCompany(companyId, language);
        return list(companyId, ownerPath(companyId));
    }

    @Override
    public List<CompanyProfileDocumentResponse> listPublic(String slug, AppLanguage language) {
        Company company = publicCompany(slug, language);
        return list(company.getId(), publicPath(slug));
    }

    @Override
    @Transactional
    public void delete(Long companyId, Long documentId, AppLanguage language) {
        ownedCompany(companyId, language);
        CompanyProfileDocument document = findDocument(companyId, documentId, language);
        document.setDeleted(true);
        documents.saveAndFlush(document);
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                deleteFile(document.getAttachId(), language);
            }
        });
    }

    @Override
    public ResponseEntity<byte[]> downloadOwned(Long companyId, Long documentId, AppLanguage language) {
        ownedCompany(companyId, language);
        return download(findDocument(companyId, documentId, language), language);
    }

    @Override
    public ResponseEntity<byte[]> downloadPublic(String slug, Long documentId, AppLanguage language) {
        Company company = publicCompany(slug, language);
        return download(findDocument(company.getId(), documentId, language), language);
    }

    private Company ownedCompany(Long companyId, AppLanguage language) {
        Company company = companies.findByIdAndDeletedAtIsNull(companyId)
                .orElseThrow(() -> error(404, "company.not.found", language));
        requireOwner(company, language);
        return company;
    }

    private void requireOwner(Company company, AppLanguage language) {
        Long profileId = SpringSecurityUtil.getProfileId();
        if (profileId == null) throw error(401, "unauthorized", language);
        if (!Objects.equals(company.getOwnerUserId(), profileId) || Boolean.TRUE.equals(company.getDeleted())
                || company.getDeletedAt() != null || Boolean.TRUE.equals(company.getIsBlocked())) {
            throw error(403, "forbidden", language);
        }
    }

    private Company publicCompany(String slug, AppLanguage language) {
        Company company = companies.findBySlugAndDeletedAtIsNullAndVerificationStatusIn(slug,
                List.of(VerificationStatus.VERIFIED, VerificationStatus.PENDING_VERIFICATION));
        if (company == null || Boolean.TRUE.equals(company.getDeleted()) || Boolean.TRUE.equals(company.getIsBlocked())) {
            throw error(404, "company.not.found", language);
        }
        return company;
    }

    private CompanyProfileDocument findDocument(Long companyId, Long documentId, AppLanguage language) {
        return documents.findByIdAndCompanyIdAndDeletedFalse(documentId, companyId)
                .orElseThrow(() -> error(404, "not.found", language));
    }

    private List<CompanyProfileDocumentResponse> list(Long companyId, String path) {
        return documents.findAllByCompanyIdAndDeletedFalseOrderByCreatedDateDescIdDesc(companyId).stream()
                .map(document -> response(document, path)).toList();
    }

    private CompanyProfileDocumentResponse response(CompanyProfileDocument document, String path) {
        CompanyProfileDocumentResponse response = new CompanyProfileDocumentResponse();
        response.setId(document.getId());
        response.setCompanyId(document.getCompanyId());
        response.setTitle(document.getTitle());
        response.setDocumentType(document.getDocumentType());
        response.setFileName(document.getFileName());
        response.setContentType(document.getContentType());
        response.setSizeBytes(document.getSizeBytes());
        response.setDownloadUrl(path + "/" + document.getId() + "/file");
        response.setCreatedAt(document.getCreatedDate());
        return response;
    }

    private ResponseEntity<byte[]> download(CompanyProfileDocument document, AppLanguage language) {
        ResponseEntity<byte[]> result;
        try {
            result = files.open(document.getAttachId());
        } catch (FeignException ex) {
            throw error(502, "file.download.failed", language);
        }
        if (result == null || !result.getStatusCode().is2xxSuccessful() || result.getBody() == null) {
            throw error(502, "file.download.failed", language);
        }
        return ResponseEntity.ok().contentType(MediaType.parseMediaType(document.getContentType()))
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment()
                        .filename(document.getFileName(), StandardCharsets.UTF_8).build().toString())
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .header("X-Content-Type-Options", "nosniff")
                .body(result.getBody());
    }

    private void deleteFile(String attachId, AppLanguage language) {
        try {
            files.delete(attachId, language.name());
        } catch (RuntimeException ex) {
            log.warn("Could not clean up company profile attachment {}", attachId, ex);
        }
    }

    private String ownerPath(Long companyId) {
        return "/api/v1/companies/" + companyId + "/profile-documents";
    }

    private String publicPath(String slug) {
        return "/api/v1/companies/public/" + slug + "/documents";
    }

    private CompanyProfileDocumentException error(int status, String code, AppLanguage language) {
        return new CompanyProfileDocumentException(status, messages.getMessage("profile.document." + code, language));
    }
}
