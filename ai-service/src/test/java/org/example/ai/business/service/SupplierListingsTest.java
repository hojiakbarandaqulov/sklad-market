package org.example.ai.business.service;

import org.example.ai.business.index.CompanyEmbeddingRepository;
import org.example.ai.business.remote.PublicBusinessClient;
import org.example.ai.business.remote.RemoteBusinessProduct;
import org.example.ai.business.remote.RemoteBusinessProductPage;
import org.example.ai.business.tool.SearchBusinessesTool;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class SupplierListingsTest {
    private final PublicBusinessClient catalog = mock(PublicBusinessClient.class);
    private final CompanyEmbeddingRepository companies = mock(CompanyEmbeddingRepository.class);
    private final SupplierListings listings = new SupplierListings(catalog, companies);

    @Test
    void onlyOwnersOfPublicMatchingListingsAreCandidates() {
        var page = new RemoteBusinessProductPage(List.of(
                product(1, "Po'lat", "APPROVED", true),
                product(2, "beda press", "APPROVED", true),
                product(3, "Armatura", "APPROVED", false),
                product(4, "Steel", "PENDING", true),
                product(5, "Металлический лист", "APPROVED", true)), 1, 50, 5L, 1);
        when(catalog.supplierProducts(anyString(), eq(7L), eq(3L))).thenReturn(page);
        listings.find("металла", 7L, 3L, 8);
        verify(companies).verifiedOwners(Set.of(1L, 5L), 8);
        verifyNoMoreInteractions(companies);
    }

    @Test
    void neverWidenSpecificProductsOrUseUnrelatedCompaniesWhenEmpty() {
        when(catalog.supplierProducts("steel pipe", null, null))
                .thenReturn(new RemoteBusinessProductPage(List.of(product(1, "Steel sheet", "APPROVED", true)),
                        1, 50, 1L, 1));
        assertThat(listings.find("steel pipe", null, null, 5)).isEmpty();
        assertThatThrownBy(() -> listings.find("%%", null, null, 5)).isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(companies);
    }

    @Test
    void routesSupplierRequestsWithoutChangingNamedCompanyLookups() {
        assertThat(SearchBusinessesTool.supplierRequest("Найди проверенных поставщиков металла")).isTrue();
        assertThat(SearchBusinessesTool.supplierRequest("Metall yetkazib beruvchilarni top")).isTrue();
        assertThat(SearchBusinessesTool.supplierRequest("Find steel suppliers")).isTrue();
        assertThat(SearchBusinessesTool.supplierRequest("Find Premium Steel Logistics")).isFalse();
    }

    private RemoteBusinessProduct product(long owner, String name, String status, boolean active) {
        return new RemoteBusinessProduct(owner, owner, 7L, name, "item-" + owner, null, null,
                null, null, null, null, null, status, active, null, null, null);
    }
}
