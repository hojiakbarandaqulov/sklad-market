package org.example.service;

import org.example.config.internal.FileClient;
import org.example.config.internal.ProductClient;
import org.example.controller.CompanyController;
import org.example.entity.Company;
import org.example.enums.VerificationStatus;
import org.example.mapper.CompanyMemberMapper;
import org.example.repository.CompanyDocumentRepository;
import org.example.repository.CompanyMemberRepository;
import org.example.repository.CompanyRepository;
import org.example.service.impl.CompanyServiceImpl;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.modelmapper.ModelMapper;
import org.springframework.http.MediaType;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.math.BigDecimal;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class CompanyProfileTest {
    private final Company company = new Company();
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        Jwt jwt = Jwt.withTokenValue("test-token")
                .header("alg", "RS256")
                .claim("profileId", 7L)
                .build();
        SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(jwt));

        company.setId(42L);
        company.setSlug("metal-system");
        company.setVerificationStatus(VerificationStatus.VERIFIED);

        CompanyRepository repository = mock(CompanyRepository.class);
        when(repository.findByIdAndOwnerUserIdAndDeletedAtIsNull(42L, 7L)).thenReturn(Optional.of(company));
        when(repository.findAllByOwnerUserIdAndDeletedAtIsNull(7L)).thenReturn(company);
        when(repository.findBySlugAndDeletedAtIsNullAndVerificationStatusIn(eq("metal-system"), anyList()))
                .thenReturn(company);
        when(repository.save(any(Company.class))).thenAnswer(call -> call.getArgument(0));

        CompanyService service = new CompanyServiceImpl(repository, mock(CompanyDocumentRepository.class),
                mock(KafkaProducerService.class), new ModelMapper(), mock(FileClient.class), mock(ProductClient.class),
                mock(CompanyProductCountService.class), mock(ResourceBundleService.class),
                mock(CompanyMemberRepository.class), mock(CompanyMemberMapper.class));
        mvc = MockMvcBuilders.standaloneSetup(new CompanyController(service)).build();
    }

    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void savesAndReturnsRegionAndProductionDataOnExistingEndpoints() throws Exception {
        assertProfile(putProfile("""
                , "annualCapacity": 1000.25, "actualAnnualOutput": 0,
                  "capacityUnit": "tonna", "capacityDataYear": 2026, "capacityNote": "Yangi sex"
                """));

        assertEquals(9L, company.getRegionId());
        assertEquals(new BigDecimal("1000.25"), company.getAnnualCapacity());
        assertProfile(mvc.perform(get("/api/v1/companies")));
        assertProfile(mvc.perform(get("/api/v1/companies/metal-system")));
    }

    @Test
    void preservesOmittedValuesAndClearsExplicitNulls() throws Exception {
        company.setAnnualCapacity(BigDecimal.TEN);
        company.setActualAnnualOutput(BigDecimal.ONE);

        putProfile("").andExpect(status().isOk());
        assertEquals(BigDecimal.TEN, company.getAnnualCapacity());

        putProfile(", \"annualCapacity\": null").andExpect(status().isOk());
        mvc.perform(get("/api/v1/companies"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.annualCapacity").hasJsonPath())
                .andExpect(jsonPath("$.data.annualCapacity").isEmpty())
                .andExpect(jsonPath("$.data.actualAnnualOutput").value(1));
    }

    private ResultActions putProfile(String productionFields) throws Exception {
        return mvc.perform(put("/api/v1/companies/42")
                .header("companyType", "MCHJ")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"name":"Metal System", "stir":"123456789", "phonePrimary":"+998900000000",
                         "regionId":9, "address":"Toshkent", "lat":"41.3", "lng":"69.2",
                         "companyCreatedDate":"2020-01-01"
                        """ + productionFields + "}"));
    }

    private void assertProfile(ResultActions response) throws Exception {
        response.andExpect(status().isOk())
                .andExpect(jsonPath("$.data.regionId").value(9))
                .andExpect(jsonPath("$.data.companyType").value("MCHJ"))
                .andExpect(jsonPath("$.data.annualCapacity").value(1000.25))
                .andExpect(jsonPath("$.data.actualAnnualOutput").value(0))
                .andExpect(jsonPath("$.data.capacityUnit").value("tonna"))
                .andExpect(jsonPath("$.data.capacityDataYear").value(2026))
                .andExpect(jsonPath("$.data.capacityNote").value("Yangi sex"));
    }
}
