package org.example.config.internal;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import org.example.dto.ApiResponse;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.*;

@FeignClient(name = "lead-service", contextId = "customerLeads")
public interface CustomerLeadClient {
    @GetMapping("/api/v1/leads/{id}")
    ApiResponse<Lead> get(@PathVariable("id") Long id, @RequestHeader("Authorization") String authorization);

    @JsonIgnoreProperties(ignoreUnknown = true)
    record Lead(Long id, Long buyerId, Long sellerId, Long companyId) {}
}
