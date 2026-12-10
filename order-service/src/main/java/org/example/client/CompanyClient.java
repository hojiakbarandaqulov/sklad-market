package org.example.client;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;

@FeignClient(name = "company-service")
public interface CompanyClient {

    @GetMapping("/internal/companies/{id}/summary")
    Summary summary(@PathVariable("id") Long id);

    @JsonIgnoreProperties(ignoreUnknown = true)
    record Summary(Long id, String name, String stir, String logoPath) {
        public Summary(Long id, String name) { this(id, name, null); }
        public Summary(Long id, String name, String stir) { this(id, name, stir, null); }
    }

    @GetMapping("/internal/companies/{id}/ownership-check")
    Ownership ownership(@PathVariable Long id, @RequestParam Long sellerId);

    record Ownership(
            Long companyId,
            boolean exists,
            boolean owner,
            boolean active
    ) {
    }
}
