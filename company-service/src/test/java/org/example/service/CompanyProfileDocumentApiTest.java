package org.example.service;

import org.example.controller.CompanyProfileDocumentController;
import org.example.dto.CompanyProfileDocumentResponse;
import org.example.exp.handle.CompanyProfileDocumentExceptionHandler;
import org.junit.jupiter.api.*;
import org.springframework.context.annotation.*;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import java.util.List;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class CompanyProfileDocumentApiTest {
    AnnotationConfigApplicationContext context;
    CompanyProfileDocumentService service;
    MockMvc mvc;

    @Configuration
    @EnableMethodSecurity(jsr250Enabled = true, proxyTargetClass = true)
    static class Config {
        @Bean CompanyProfileDocumentService service() { return mock(CompanyProfileDocumentService.class); }
        @Bean CompanyProfileDocumentController controller(CompanyProfileDocumentService service) {
            return new CompanyProfileDocumentController(service);
        }
    }

    @BeforeEach
    void setUp() {
        context = new AnnotationConfigApplicationContext(Config.class);
        service = context.getBean(CompanyProfileDocumentService.class);
        ResourceBundleService messages = mock(ResourceBundleService.class);
        when(messages.getMessage(anyString(), any(org.example.enums.AppLanguage.class)))
                .thenAnswer(call -> call.getArgument(0));
        mvc = MockMvcBuilders.standaloneSetup(context.getBean(CompanyProfileDocumentController.class))
                .setControllerAdvice(new CompanyProfileDocumentExceptionHandler(messages)).build();
    }

    @AfterEach void cleanUp() { SecurityContextHolder.clearContext(); context.close(); }

    @Test
    void anonymousCanListPublicDocumentsWithoutToken() throws Exception {
        when(service.listPublic(eq("metal-system"), any())).thenReturn(List.of());
        mvc.perform(get("/api/v1/companies/public/metal-system/documents"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data").isArray());
    }

    @Test
    void buyerCannotManageDocuments() throws Exception {
        signIn("BUYER");
        mvc.perform(get("/api/v1/companies/7/profile-documents"))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.success").value(false));
        mvc.perform(delete("/api/v1/companies/7/profile-documents/4"))
                .andExpect(status().isForbidden());
        verifyNoInteractions(service);
    }

    @Test
    void sellerCanSendMultipartAndPublicResponseContainsNoStorageId() throws Exception {
        signIn("SELLER");
        var result = new CompanyProfileDocumentResponse(); result.setId(4L); result.setTitle("ISO");
        when(service.upload(eq(7L), any(), any(), any())).thenReturn(result);
        mvc.perform(multipart("/api/v1/companies/7/profile-documents")
                .file(new MockMultipartFile("file", "iso.pdf", "application/pdf", new byte[]{1}))
                .param("title", "ISO").param("documentType", "CERTIFICATE"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.id").value(4))
                .andExpect(jsonPath("$.data.attachId").doesNotExist());
    }

    @Test
    void invalidMultipartFieldsReturn400WithoutServiceCall() throws Exception {
        signIn("SELLER");
        for (String type : List.of("CERTIFICATE", "INVALID")) {
            mvc.perform(multipart("/api/v1/companies/7/profile-documents")
                    .file(new MockMultipartFile("file", "iso.pdf", "application/pdf", new byte[]{1}))
                    .param("title", " ").param("documentType", type))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.success").value(false));
        }
        mvc.perform(multipart("/api/v1/companies/7/profile-documents")
                .param("title", "ISO").param("documentType", "CERTIFICATE"))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(service);
    }

    private void signIn(String role) {
        Jwt jwt = Jwt.withTokenValue("test").header("alg", "RS256").claim("profileId", 10L).build();
        SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(jwt,
                List.of(new SimpleGrantedAuthority("ROLE_" + role))));
    }
}
