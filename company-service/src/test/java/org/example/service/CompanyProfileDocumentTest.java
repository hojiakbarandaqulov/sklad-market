package org.example.service;

import org.example.config.internal.FileClient;
import org.example.dto.*;
import org.example.dto.attach.AttachDto;
import org.example.entity.*;
import org.example.enums.*;
import org.example.exp.CompanyProfileDocumentException;
import org.example.repository.*;
import org.example.service.impl.CompanyProfileDocumentServiceImpl;
import org.junit.jupiter.api.*;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import java.nio.charset.StandardCharsets;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class CompanyProfileDocumentTest {
    CompanyRepository companies;
    CompanyProfileDocumentRepository documents;
    FileClient files;
    CompanyProfileDocumentService service;
    Company company;
    CompanyProfileDocument document;
    CompanyProfileDocumentRequest request;
    MockMultipartFile file;

    @BeforeEach
    void setUp() {
        companies = mock(CompanyRepository.class);
        documents = mock(CompanyProfileDocumentRepository.class);
        files = mock(FileClient.class);
        ResourceBundleService messages = mock(ResourceBundleService.class);
        when(messages.getMessage(anyString(), any(AppLanguage.class))).thenAnswer(call -> call.getArgument(0));
        service = new CompanyProfileDocumentServiceImpl(companies, documents, files, messages);
        company = new Company();
        company.setId(7L); company.setOwnerUserId(10L); company.setSlug("metal-system");
        company.setIsBlocked(false); company.setVerificationStatus(VerificationStatus.VERIFIED);
        when(companies.findForMembershipUpdate(7L)).thenReturn(Optional.of(company));
        when(companies.findByIdAndDeletedAtIsNull(7L)).thenReturn(Optional.of(company));
        when(companies.findBySlugAndDeletedAtIsNullAndVerificationStatusIn(eq("metal-system"), anyList()))
                .thenReturn(company);
        document = new CompanyProfileDocument();
        document.setId(4L); document.setCompanyId(7L); document.setTitle("ISO 9001");
        document.setDocumentType(ProfileDocumentType.CERTIFICATE); document.setAttachId("file-id.pdf");
        document.setFileName("sertifikat.pdf"); document.setContentType("application/pdf"); document.setSizeBytes(10L);
        when(documents.findByIdAndCompanyIdAndDeletedFalse(4L, 7L)).thenReturn(Optional.of(document));
        when(documents.findAllByCompanyIdAndDeletedFalseOrderByCreatedDateDescIdDesc(7L)).thenReturn(List.of(document));
        when(documents.saveAndFlush(any())).thenAnswer(call -> {
            CompanyProfileDocument saved = call.getArgument(0); saved.setId(4L); return saved;
        });
        AttachDto attachment = new AttachDto(); attachment.setId("file-id.pdf");
        when(files.upload(any(), eq("UZ"))).thenReturn(ApiResponse.successResponse(attachment));
        request = new CompanyProfileDocumentRequest();
        request.setTitle("  ISO 9001  "); request.setDocumentType(ProfileDocumentType.CERTIFICATE);
        file = new MockMultipartFile("file", "sertifikat.pdf", "application/pdf", "%PDF-1.4 test".getBytes(StandardCharsets.UTF_8));
        signIn(10L);
        TransactionSynchronizationManager.initSynchronization();
    }

    @AfterEach
    void cleanUp() {
        SecurityContextHolder.clearContext();
        TransactionSynchronizationManager.clearSynchronization();
    }

    @Test
    void ownerUploadsAndGetsManagedDownloadUrl() {
        var result = service.upload(7L, request, file, AppLanguage.UZ);
        assertEquals("ISO 9001", result.getTitle());
        assertEquals(ProfileDocumentType.CERTIFICATE, result.getDocumentType());
        assertEquals("/api/v1/companies/7/profile-documents/4/file", result.getDownloadUrl());
        assertEquals("sertifikat.pdf", result.getFileName());
        verify(files).upload(file, "UZ");
    }

    @Test
    void anotherSellerCannotUploadListDeleteOrDownload() {
        signIn(99L);
        assertStatus(403, () -> service.upload(7L, request, file, AppLanguage.UZ));
        assertStatus(403, () -> service.listOwned(7L, AppLanguage.UZ));
        assertStatus(403, () -> service.delete(7L, 4L, AppLanguage.UZ));
        assertStatus(403, () -> service.downloadOwned(7L, 4L, AppLanguage.UZ));
        verifyNoInteractions(files, documents);
    }

    @Test
    void anonymousCannotManageButCanReadPublicDocuments() {
        SecurityContextHolder.clearContext();
        assertStatus(401, () -> service.listOwned(7L, AppLanguage.UZ));
        var result = service.listPublic("metal-system", AppLanguage.UZ);
        assertEquals(1, result.size());
        assertEquals("/api/v1/companies/public/metal-system/documents/4/file", result.getFirst().getDownloadUrl());
    }

    @Test
    void missingOrNonPublicCompanyCannotExposeDocuments() {
        when(companies.findBySlugAndDeletedAtIsNullAndVerificationStatusIn(eq("draft"), anyList())).thenReturn(null);
        assertStatus(404, () -> service.listPublic("draft", AppLanguage.UZ));
        company.setIsBlocked(true);
        assertStatus(404, () -> service.listPublic("metal-system", AppLanguage.UZ));
        company.setIsBlocked(false); company.setDeleted(true);
        assertStatus(404, () -> service.downloadPublic("metal-system", 4L, AppLanguage.UZ));
        verifyNoInteractions(files, documents);
    }

    @Test
    void downloadIsScopedToCompanyAndReturnsAttachment() {
        assertStatus(404, () -> service.downloadPublic("metal-system", 999L, AppLanguage.UZ));
        byte[] bytes = "pdf".getBytes(StandardCharsets.UTF_8);
        when(files.open("file-id.pdf")).thenReturn(ResponseEntity.ok(bytes));
        var result = service.downloadPublic("metal-system", 4L, AppLanguage.UZ);
        assertArrayEquals(bytes, result.getBody());
        assertEquals("no-store", result.getHeaders().getCacheControl());
        assertTrue(result.getHeaders().getContentDisposition().isAttachment());
    }

    @Test
    void rejectsEmptyUnsupportedAndOversizedFilesBeforeUpload() {
        assertStatus(400, () -> service.upload(7L, request,
                new MockMultipartFile("file", new byte[0]), AppLanguage.UZ));
        assertStatus(400, () -> service.upload(7L, request,
                new MockMultipartFile("file", "script.html", "text/html", new byte[]{1}), AppLanguage.UZ));
        assertStatus(413, () -> service.upload(7L, request,
                new MockMultipartFile("file", "big.pdf", "application/pdf", new byte[2097153]), AppLanguage.UZ));
        verifyNoInteractions(files);
    }

    @Test
    void rejectsLimitBeforeRemoteUpload() {
        when(documents.countByCompanyIdAndDeletedFalse(7L)).thenReturn(20L);
        assertStatus(409, () -> service.upload(7L, request, file, AppLanguage.UZ));
        verifyNoInteractions(files);
    }

    @Test
    void wordDocumentsAndPathSanitizationAreSupported() {
        var word = new MockMultipartFile("file", "C:\\temp\\contract.DOCX",
                "application/octet-stream", new byte[]{1, 2});
        var response = service.upload(7L, request, word, AppLanguage.UZ);
        assertEquals("contract.DOCX", response.getFileName());
        assertEquals("application/vnd.openxmlformats-officedocument.wordprocessingml.document", response.getContentType());
    }

    @Test
    void invalidRemoteUploadAndMissingRemoteFileReturnGatewayError() {
        when(files.upload(any(), anyString())).thenReturn(ApiResponse.successResponse(new AttachDto()));
        assertStatus(502, () -> service.upload(7L, request, file, AppLanguage.UZ));
        when(files.open(anyString())).thenReturn(ResponseEntity.notFound().build());
        assertStatus(502, () -> service.downloadOwned(7L, 4L, AppLanguage.UZ));
    }

    @Test
    void uploadRollbackCleansRemoteFileButCommitRetainsIt() {
        service.upload(7L, request, file, AppLanguage.UZ);
        var synchronization = TransactionSynchronizationManager.getSynchronizations().getFirst();
        synchronization.afterCompletion(TransactionSynchronization.STATUS_COMMITTED);
        verify(files, never()).delete(anyString(), anyString());
        synchronization.afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK);
        verify(files).delete("file-id.pdf", "UZ");
    }

    @Test
    void deletionHidesRecordBeforeDeletingRemoteFileAfterCommit() {
        service.delete(7L, 4L, AppLanguage.UZ);
        assertTrue(document.getDeleted());
        verify(files, never()).delete(anyString(), anyString());
        TransactionSynchronizationManager.getSynchronizations().getFirst().afterCommit();
        verify(files).delete("file-id.pdf", "UZ");
    }

    private void signIn(Long profileId) {
        var jwt = Jwt.withTokenValue("test").header("alg", "RS256").claim("profileId", profileId).build();
        SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(jwt));
    }

    private void assertStatus(int status, Runnable action) {
        assertEquals(status, assertThrows(CompanyProfileDocumentException.class, action::run).getStatus());
    }
}
