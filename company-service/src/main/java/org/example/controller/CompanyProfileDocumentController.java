package org.example.controller;

import jakarta.annotation.security.PermitAll;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.example.dto.*;
import org.example.enums.AppLanguage;
import org.example.service.CompanyProfileDocumentService;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import java.util.List;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/companies")
public class CompanyProfileDocumentController {
    private final CompanyProfileDocumentService service;

    @PostMapping(value = "/{companyId}/profile-documents", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @PreAuthorize("hasRole('SELLER')")
    public ApiResponse<CompanyProfileDocumentResponse> upload(
            @PathVariable Long companyId,
            @Valid @ModelAttribute CompanyProfileDocumentRequest request,
            @RequestParam("file") MultipartFile file,
            @RequestHeader(value = "Accept-Language", defaultValue = "UZ") AppLanguage language) {
        return ApiResponse.successResponse(service.upload(companyId, request, file, language));
    }

    @GetMapping("/{companyId}/profile-documents")
    @PreAuthorize("hasRole('SELLER')")
    public ApiResponse<List<CompanyProfileDocumentResponse>> listOwned(
            @PathVariable Long companyId,
            @RequestHeader(value = "Accept-Language", defaultValue = "UZ") AppLanguage language) {
        return ApiResponse.successResponse(service.listOwned(companyId, language));
    }

    @DeleteMapping("/{companyId}/profile-documents/{documentId}")
    @PreAuthorize("hasRole('SELLER')")
    public ApiResponse<Boolean> delete(@PathVariable Long companyId, @PathVariable Long documentId,
            @RequestHeader(value = "Accept-Language", defaultValue = "UZ") AppLanguage language) {
        service.delete(companyId, documentId, language);
        return ApiResponse.successResponse(true);
    }

    @GetMapping("/{companyId}/profile-documents/{documentId}/file")
    @PreAuthorize("hasRole('SELLER')")
    public ResponseEntity<byte[]> downloadOwned(@PathVariable Long companyId, @PathVariable Long documentId,
            @RequestHeader(value = "Accept-Language", defaultValue = "UZ") AppLanguage language) {
        return service.downloadOwned(companyId, documentId, language);
    }

    @PermitAll
    @GetMapping("/public/{slug}/documents")
    public ApiResponse<List<CompanyProfileDocumentResponse>> listPublic(@PathVariable String slug,
            @RequestHeader(value = "Accept-Language", defaultValue = "UZ") AppLanguage language) {
        return ApiResponse.successResponse(service.listPublic(slug, language));
    }

    @PermitAll
    @GetMapping("/public/{slug}/documents/{documentId}/file")
    public ResponseEntity<byte[]> downloadPublic(@PathVariable String slug, @PathVariable Long documentId,
            @RequestHeader(value = "Accept-Language", defaultValue = "UZ") AppLanguage language) {
        return service.downloadPublic(slug, documentId, language);
    }
}
