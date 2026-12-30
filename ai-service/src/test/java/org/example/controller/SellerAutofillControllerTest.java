package org.example.controller;

import org.example.config.SecurityConfig;
import org.example.ai.autofill.*;
import org.example.ai.guardrail.RpmRateLimiter;
import java.io.IOException;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.util.List;
import java.util.Map;

import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;


@WebMvcTest(controllers = SellerAutofillController.class)
@Import({SecurityConfig.class, ProductReference.class, RpmRateLimiter.class})
@TestPropertySource(properties = "server.domain=http://localhost")
class SellerAutofillControllerTest {
    @Autowired MockMvc mvc;
    @Autowired JwtAuthenticationConverter jwtAuthenticationConverter;
    @MockBean JwtDecoder decoder;
    @MockBean SellerDirectories directories;
    @MockBean ClassifierLinks links;
    @MockBean ClassifierSearch search;

    private RequestPostProcessor role(String role) {
        return jwt().jwt(b -> b.claim("realm_access", Map.of("roles", List.of(role))))
                .authorities(j -> jwtAuthenticationConverter.convert(j).getAuthorities());
    }

    @Test
    void unauthenticatedAndNonSellerCannotAccessAnyLookup() throws Exception {
        for (String path : List.of("companies", "classify", "classify/names", "classify/related")) {
            String url = "/api/v1/ai/seller/" + path;
            String body = """
                    {"query":"test","field":"skp","code":"17.12.14.0"}
                    """;
            mvc.perform(post(url).contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().isUnauthorized());
            mvc.perform(post(url).with(role("BUYER")).contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().isForbidden());
        }
    }

    @Test
    void sellerGetsCatalogAndValidation() throws Exception {
        mvc.perform(post("/api/v1/ai/seller/classify").with(role("SELLER"))
                .contentType(MediaType.APPLICATION_JSON).content("{\"query\":\"Бумага форматная белая\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data[0].code").value("17.12.14.109-00001"));
        mvc.perform(post("/api/v1/ai/seller/classify/names").with(role("SELLER"))
                .contentType(MediaType.APPLICATION_JSON).content("{\"query\":\"Кресло офис\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data[0].code").value("31.01.11.150-00006"));
        mvc.perform(post("/api/v1/ai/seller/classify/names").with(role("SELLER"))
                .header("Accept-Language", "UZ")
                .contentType(MediaType.APPLICATION_JSON).content("{\"query\":\"shakar\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data[0].name").value("Shakar"));
        when(directories.enktNames("stul")).thenReturn(List.of(
                new CodeOption("enkt", "31.09.14.110-00001", "Plastik stul", "ICPPA", null),
                new CodeOption("enkt", "31.01.11.150-00012", "Aylanadigan stul", "ICPPA", null)));
        mvc.perform(post("/api/v1/ai/seller/classify/names").with(role("SELLER"))
                .header("Accept-Language", "UZ")
                .contentType(MediaType.APPLICATION_JSON).content("{\"query\":\"stul\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].name").value("Stullar"))
                .andExpect(jsonPath("$.data[1].name").value("Plastik stul"))
                .andExpect(jsonPath("$.data[1].code").value("31.09.14.110-00001"));
        mvc.perform(post("/api/v1/ai/seller/companies").with(role("SELLER"))
                .contentType(MediaType.APPLICATION_JSON).content("{\"query\":\"1234\"}"))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/v1/ai/seller/classify").with(role("SELLER"))
                .contentType(MediaType.APPLICATION_JSON).content("{broken"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void temporaryFailureDoesNotExposeProviderData() throws Exception {
        when(directories.companies("Test", "ru")).thenThrow(new IOException("private details"));
        mvc.perform(post("/api/v1/ai/seller/companies").with(role("SELLER"))
                .contentType(MediaType.APPLICATION_JSON).content("{\"query\":\"Test\"}"))
                .andExpect(status().isServiceUnavailable()).andExpect(jsonPath("$.message").value("Directory unavailable"));
    }
}
