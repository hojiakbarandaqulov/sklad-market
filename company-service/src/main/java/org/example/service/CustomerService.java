package org.example.service;

import org.example.dto.customer.CustomerCreateRequest;
import org.example.dto.customer.CustomerDetailsResponse;
import org.example.dto.customer.CustomerListResponse;
import org.example.dto.customer.CustomerResponse;
import org.example.dto.customer.CustomerUpdateRequest;
import org.example.enums.AppLanguage;
import org.springframework.http.ResponseEntity;
import org.springframework.web.multipart.MultipartFile;

public interface CustomerService {
    java.util.List<org.example.dto.customer.BuyerContract> myContracts(AppLanguage language);
    ResponseEntity<byte[]> myContractFile(Long id, AppLanguage language);
    CustomerResponse linkBuyer(Long id, Long leadId, AppLanguage language);

    CustomerDetailsResponse details(Long id, AppLanguage language);

    CustomerResponse create(CustomerCreateRequest request, MultipartFile file, AppLanguage language);

    CustomerListResponse list(Long companyId, String search, Boolean hasFile, boolean hasDebt,
                              int page, int perPage, AppLanguage language);

    CustomerResponse get(Long id, AppLanguage language);

    CustomerResponse update(Long id, CustomerUpdateRequest request, AppLanguage language);

    void archive(Long id, AppLanguage language);

    CustomerResponse uploadContract(Long id, MultipartFile file, AppLanguage language);

    ResponseEntity<byte[]> downloadContract(Long id, AppLanguage language);
}
