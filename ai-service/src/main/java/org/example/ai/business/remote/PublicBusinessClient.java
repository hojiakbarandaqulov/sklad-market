package org.example.ai.business.remote;

import org.example.ai.gateway.GatewayNotFoundException;
import org.example.ai.gateway.GatewayUnavailableException;
import org.example.ai.gateway.dto.GatewayEnvelope;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpHeaders;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.time.Duration;

/** Credential-free crawler for public company and catalog projections. */
@Component
public class PublicBusinessClient {

    private final RestClient restClient;
    private final RestClient supplierClient;

    public PublicBusinessClient(
            @Value("${ai.gateway.base-url}") String baseUrl,
            @Value("${ai.limits.request-timeout-seconds:60}") int timeoutSeconds) {
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        int timeoutMillis = (int) Duration.ofSeconds(timeoutSeconds).toMillis();
        requestFactory.setConnectTimeout(timeoutMillis);
        requestFactory.setReadTimeout(timeoutMillis);
        this.restClient = RestClient.builder().baseUrl(baseUrl).requestFactory(requestFactory).build();
        var shortRequest = new SimpleClientHttpRequestFactory();
        shortRequest.setConnectTimeout(1000);
        shortRequest.setReadTimeout(1500);
        this.supplierClient = RestClient.builder().baseUrl(baseUrl).requestFactory(shortRequest).build();
    }

    public RemoteBusinessProductPage supplierProducts(String term, Long categoryId, Long regionId) {
        var envelope = supplierClient.get().uri(builder -> {
            builder.path("/api/v1/catalog").queryParam("q", "{q}").queryParam("page", 1).queryParam("perPage", 50);
            if (categoryId != null) builder.queryParam("category", categoryId);
            if (regionId != null) builder.queryParam("regionId", regionId);
            return builder.build(term);
        }).header(HttpHeaders.ACCEPT_LANGUAGE, "UZ").retrieve()
                .body(new ParameterizedTypeReference<GatewayEnvelope<RemoteBusinessProductPage>>() {});
        return envelope != null && Boolean.TRUE.equals(envelope.success()) ? envelope.data() : null;
    }

    public RemoteBusinessProductPage fetchProducts(int page, int perPage) {
        GatewayEnvelope<RemoteBusinessProductPage> envelope = get(
                "/api/v1/products/all?page={page}&per_page={perPage}",
                new ParameterizedTypeReference<GatewayEnvelope<RemoteBusinessProductPage>>() {},
                page, perPage);
        return envelope == null ? null : envelope.data();
    }

    public RemoteCompanyPage fetchVerifiedCompanies(int page, int perPage) {
        GatewayEnvelope<RemoteCompanyPage> envelope = get(
                "/api/v1/companies/search?verified=true&page={page}&per_page={perPage}",
                new ParameterizedTypeReference<GatewayEnvelope<RemoteCompanyPage>>() {},
                page, perPage);
        return envelope == null ? null : envelope.data();
    }

    /**
     * Live, read-only fallback for dashboard discovery while the separate AI index is warming up.
     * The catalog endpoint already enforces the platform's public product visibility rules.
     */
    public RemoteBusinessProductPage searchPublicProducts(String query, int perPage) {
        GatewayEnvelope<RemoteBusinessProductPage> envelope = get(
                "/api/v1/catalog?q={query}&page=1&perPage={perPage}",
                new ParameterizedTypeReference<GatewayEnvelope<RemoteBusinessProductPage>>() {},
                query, perPage);
        return envelope == null ? null : envelope.data();
    }

    /** Live, read-only verified-company fallback used only when the AI index has no match. */
    public RemoteCompanyPage searchVerifiedCompanies(String query, int perPage) {
        GatewayEnvelope<RemoteCompanyPage> envelope = get(
                "/api/v1/companies/search?q={query}&verified=true&page=1&per_page={perPage}",
                new ParameterizedTypeReference<GatewayEnvelope<RemoteCompanyPage>>() {},
                query, perPage);
        return envelope == null ? null : envelope.data();
    }

    private <T> T get(String uri, ParameterizedTypeReference<T> type, Object... variables) {
        try {
            return restClient.get().uri(uri, variables)
                    .header(HttpHeaders.ACCEPT_LANGUAGE, "UZ")
                    .retrieve().body(type);
        } catch (HttpStatusCodeException e) {
            if (e.getStatusCode().is4xxClientError()) {
                throw new GatewayNotFoundException("Public business endpoint rejected " + uri, e);
            }
            throw new GatewayUnavailableException("Public business endpoint failed " + uri, e);
        } catch (RestClientException e) {
            throw new GatewayUnavailableException("Public business endpoint unavailable " + uri, e);
        }
    }
}
