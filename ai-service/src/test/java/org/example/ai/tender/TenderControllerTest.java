package org.example.ai.tender;

import org.example.ai.guardrail.RpmRateLimiter;
import org.example.config.SecurityConfig;
import org.example.controller.TenderController;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.context.annotation.Import;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.util.List;
import java.util.Map;

import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest(controllers = TenderController.class, properties = {"server.domain=http://localhost", "ai.tenders.enabled=true"})
@Import({SecurityConfig.class, RpmRateLimiter.class, TenderService.class})
class TenderControllerTest {
    private static final String ROOT = "/api/v1/ai/seller/tenders";
    @Autowired MockMvc mvc;
    @Autowired JwtAuthenticationConverter converter;
    @MockitoBean JwtDecoder decoder;
    @MockitoBean TenderStore store;
    @MockitoBean TenderInventory inventory;
    @MockitoBean TenderSms sms;

    private RequestPostProcessor role(String role) {
        return jwt().jwt(b -> b.subject("seller").claim("realm_access", Map.of("roles", List.of(role))))
                .authorities(j -> converter.convert(j).getAuthorities());
    }

    @Test
    void onlySellerCanReadOrChangeAlerts() throws Exception {
        for (var request : List.of(get(ROOT), get(ROOT + "/unread"), put(ROOT + "/sms?enabled=true"),
                put(ROOT + "/21").contentType("application/json").content("{}"))) {
            mvc.perform(request).andExpect(status().isUnauthorized());
            mvc.perform(request.with(role("BUYER"))).andExpect(status().isForbidden());
        }
        verifyNoInteractions(inventory, store, sms);
    }

    @Test
    void deniedWarehouseCannotExposeCachedTenders() throws Exception {
        when(inventory.owner(any())).thenThrow(new org.example.ai.gateway.GatewayNotFoundException("private", null));
        mvc.perform(get(ROOT).with(role("SELLER"))).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.message").value("Warehouse access unavailable"));
        verifyNoInteractions(store, sms);
    }

    @Test
    void expiredOrForeignTenderCannotBeMarkedAsSuccessfullyViewed() throws Exception {
        var owner = new TenderStore.Owner("seller", 41);
        when(inventory.owner(any())).thenReturn(owner);
        when(store.view(owner, 21, true)).thenReturn(false);
        mvc.perform(put(ROOT + "/21").with(role("SELLER")).contentType("application/json")
                .content("{\"saved\":true}"))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.success").value(false));
    }

    @Test
    void rejectsNonPositiveIdAndNullAction() throws Exception {
        mvc.perform(put(ROOT + "/-1").with(role("SELLER")).contentType("application/json").content("{}"))
                .andExpect(status().isBadRequest());
        mvc.perform(put(ROOT + "/21").with(role("SELLER")).contentType("application/json").content("null"))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(store);
    }

    @Test
    void allSearchFindsCyrillicLotWithoutReadingWarehouseStock() throws Exception {
        var owner = new TenderStore.Owner("seller", 41);
        when(inventory.owner(any())).thenReturn(owner);
        var lot = TenderTest.lot(21, "Арматура стальная", Map.of());
        when(store.all(owner, false)).thenReturn(new TenderService.Feed(
                List.of(new TenderService.Card(lot, List.of(), false, false)), false, 0, false, false));
        mvc.perform(get(ROOT).param("scope", "all").param("q", "armatura").with(role("SELLER")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.items[0].lot.id").value(21));
        verify(inventory, never()).snapshot(any(), anyLong());
        verify(store, never()).sync(any(), any());
    }

    @Test
    void ignoresClientSuppliedOwnerAndUsesAuthenticatedWarehouse() throws Exception {
        var owner = new TenderStore.Owner("seller", 41);
        when(inventory.owner(argThat(ctx -> ctx.userSub().equals("seller")))).thenReturn(owner);
        when(store.fresh(owner)).thenReturn(true);
        when(store.unread(owner)).thenReturn(3);
        when(store.view(owner, 21, true)).thenReturn(true);
        when(store.feed(owner, false)).thenReturn(new TenderService.Feed(List.of(), false, 0, false, false));

        mvc.perform(get(ROOT + "/unread?companyId=7").with(role("SELLER")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data").value(3));
        mvc.perform(get(ROOT).with(role("SELLER"))).andExpect(status().isOk()).andExpect(jsonPath("$.data.items").isArray());
        mvc.perform(put(ROOT + "/21").with(role("SELLER")).contentType("application/json")
                .content("{\"saved\":true,\"companyId\":7}")).andExpect(status().isOk()).andExpect(jsonPath("$.data").value(true));
        mvc.perform(put(ROOT + "/sms?enabled=false").with(role("SELLER")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data").value(false));
        verify(sms).consent(owner, false);
        verify(inventory, never()).snapshot(any(), eq(41L));
    }
}
