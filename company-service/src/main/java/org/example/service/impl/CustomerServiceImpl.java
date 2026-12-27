package org.example.service.impl;

import feign.FeignException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.example.config.internal.FileClient;
import org.example.config.internal.CustomerLeadClient;
import org.example.config.internal.OrderClient;
import org.example.dto.ApiResponse;
import org.example.dto.attach.AttachDto;
import org.example.dto.customer.*;
import org.example.dto.orderInternal.Costumers;
import org.example.dto.orderInternal.OrderCostumerDebitResponse;
import org.example.dto.orderInternal.CustomerAccountResponse;
import org.example.entity.Company;
import org.example.entity.Customer;
import org.example.enums.AppLanguage;
import org.example.enums.Currency;
import org.example.exp.CustomerException;
import org.example.repository.CompanyRepository;
import org.example.repository.CustomerRepository;
import org.example.utils.SpringSecurityUtil;
import org.example.service.CustomerService;
import org.example.service.ResourceBundleService;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.multipart.MultipartFile;

import java.nio.charset.StandardCharsets;
import java.math.BigDecimal;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

@Slf4j
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class CustomerServiceImpl implements CustomerService {
    private static final long MAX_CONTRACT_BYTES = 2 * 1024 * 1024;
    private static final Map<String, String> CONTRACT_TYPES = Map.of(
            "pdf", "application/pdf", "doc", "application/msword",
            "docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
            "jpg", "image/jpeg", "jpeg", "image/jpeg", "png", "image/png", "webp", "image/webp");

    private final CustomerRepository customers;
    private final CompanyRepository companies;
    private final FileClient files;
    private final OrderClient orderClient;
    private final CustomerLeadClient leads;
    private final ResourceBundleService messageService;

    @Override
    @Transactional
    public CustomerResponse create(CustomerCreateRequest request, MultipartFile file, AppLanguage language) {
        Company company = companies.findByIdAndDeletedAtIsNull(request.getCompanyId())
                .orElseThrow(() -> new CustomerException(404, messageService.getMessage("customer.company.not.found", language)));
        requireOwner(company, language);
        Customer customer = new Customer();
        customer.setCompany(company);

        if (request.getLeadId() != null) {
            bindBuyer(customer, request.getLeadId(), language);
        }
        customer.setName(request.getName().strip());
        customer.setContractNumber(request.getContractNumber().strip());
        customer.setPhone(normalizePhone(request.getPhone()));
        customer.setPaymentTermDays(request.getPaymentTermDays());
        applyStir(customer, request.getStir());
        if (file != null) {
            attach(customer, file, language);
        }
        return response(customers.saveAndFlush(customer));
    }

    @Override
    public CustomerListResponse list(Long companyId, String search, Boolean hasFile, boolean hasDebt,
                                     int page, int perPage, AppLanguage language) {
        Company company = companies.findByIdAndDeletedAtIsNull(companyId)
                .orElseThrow(() -> new CustomerException(404, messageService.getMessage("customer.company.not.found", language)));
        requireOwner(company, language);
        Map<Long, Costumers> debts = loadDebts(companyId, language);
        boolean debtsAvailable = debts != null;
        if (hasDebt && !debtsAvailable) {
            throw new CustomerException(503, messageService.getMessage("customer.debt.unavailable", language));
        }

        String term = search == null ? "" : search.strip().toLowerCase(Locale.ROOT);
        PageRequest pageable = PageRequest.of(page - 1, perPage, Sort.by(Sort.Direction.DESC, "createdDate", "id"));
        Page<Customer> result;
        CustomerSummary customerTotals;
        if (!hasDebt) {
            result = customers.search(companyId, term, hasFile, pageable);
            customerTotals = customers.summarize(companyId, term, hasFile);
        } else if (debts.isEmpty()) {
            result = Page.empty(pageable);
            customerTotals = new CustomerSummary(0, 0, 0.0);
        } else {
            result = customers.searchDebtors(companyId, term, hasFile, debts.keySet(), pageable);
            customerTotals = customers.summarizeDebtors(companyId, term, hasFile, debts.keySet());
        }

        Long unpaidInvoiceCount = null;
        if (debtsAvailable) {
            unpaidInvoiceCount = debts.isEmpty() ? 0L : customers.findMatchingDebtorIds(companyId, term, hasFile, debts.keySet())
                    .stream().mapToLong(id -> debts.get(id).getUnpaidInvoiceCount()).sum();
        }
        CustomerSummary summary = new CustomerSummary(customerTotals.customersCount(),
                customerTotals.withContractFileCount(), Objects.requireNonNullElse(customerTotals.averagePaymentTermDays(), 0.0),
                unpaidInvoiceCount, debtsAvailable);
        return new CustomerListResponse(result.getContent().stream()
                .map(customer -> response(customer, debtsAvailable ? debts.get(customer.getId()) : null, debtsAvailable))
                .toList(),
                new CustomerListResponse.Meta(result.getTotalElements(), page, perPage, result.getTotalPages()), summary);
    }

    private Map<Long, Costumers> loadDebts(Long companyId, AppLanguage language) {
        JwtAuthenticationToken authentication =
                (JwtAuthenticationToken) SecurityContextHolder.getContext().getAuthentication();
        String authorization = "Bearer " + authentication.getToken().getTokenValue();
        ApiResponse<OrderCostumerDebitResponse> response;
        try {
            response = orderClient.orderDebit(companyId, language.name(), authorization);
        } catch (FeignException exception) {
            log.warn("Could not load customer debts, companyId={}, upstreamStatus={}, failure={}",
                    companyId, exception.status(), exception.getClass().getSimpleName());
            return null;
        }
        if (response == null || !Boolean.TRUE.equals(response.getSuccess()) || response.getData() == null
                || !companyId.equals(response.getData().companyId()) || response.getData().costumers() == null) {
            log.warn("Invalid customer debt response, companyId={}", companyId);
            return null;
        }

        Map<Long, Costumers> debts = new HashMap<>();
        for (Costumers debt : response.getData().costumers()) {
            if (debt == null || debt.getCustomerId() == null || debt.getAmountByCurrency() == null
                    || debt.getUnpaidInvoiceCount() == null || debt.getUnpaidInvoiceCount() <= 0
                    || debts.putIfAbsent(debt.getCustomerId(), debt) != null) {
                log.warn("Invalid customer debt entry, companyId={}", companyId);
                return null;
            }
        }
        return debts;
    }

    @Override
    public CustomerResponse get(Long id, AppLanguage language) {
        return response(ownedCustomer(id, language));
    }

    @Override
    public CustomerDetailsResponse details(Long id, AppLanguage language) {
        Customer customer = ownedCustomer(id, language);
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        if (!(authentication instanceof JwtAuthenticationToken jwt)) {
            throw new CustomerException(403, messageService.getMessage("customer.company.forbidden", language));
        }
        ApiResponse<CustomerAccountResponse> account;
        try {
            account = orderClient.customerAccount(id, customer.getCompany().getId(), language.name(),
                    "Bearer " + jwt.getToken().getTokenValue());
        } catch (FeignException exception) {
            throw new CustomerException(503, messageService.getMessage("customer.debt.unavailable", language));
        }
        if (account == null || !Boolean.TRUE.equals(account.getSuccess()) || account.getData() == null
                || !id.equals(account.getData().customerId())
                || !customer.getCompany().getId().equals(account.getData().companyId())) {
            throw new CustomerException(503, messageService.getMessage("customer.debt.unavailable", language));
        }
        return new CustomerDetailsResponse(response(customer), account.getData());
    }

    @Override
    @Transactional
    public CustomerResponse update(Long id, CustomerUpdateRequest request, AppLanguage language) {
        Customer customer = ownedCustomer(id, language);
        if (request.name() != null) {
            customer.setName(request.name().strip());
        }
        if (request.contractNumber() != null) {
            customer.setContractNumber(request.contractNumber().strip());
        }
        if (request.phone() != null) {
            customer.setPhone(normalizePhone(request.phone()));
        }
        if (request.paymentTermDays() != null) {
            customer.setPaymentTermDays(request.paymentTermDays());
        }
        applyStir(customer, request.stir());
        return response(customers.saveAndFlush(customer));
    }

    @Override
    @Transactional
    public void archive(Long id, AppLanguage language) {
        Customer customer = customers.findById(id)
                .orElseThrow(() -> new CustomerException(404, messageService.getMessage("customer.not.found", language)));
        requireOwner(customer.getCompany(), language);
        customer.setDeleted(true);
        customers.saveAndFlush(customer);
    }

    @Override
    @Transactional
    public CustomerResponse uploadContract(Long id, MultipartFile file, AppLanguage language) {
        Customer customer = ownedCustomer(id, language);
        attach(customer, file, language);
        return response(customers.saveAndFlush(customer));
    }

    @Override
    public ResponseEntity<byte[]> downloadContract(Long id, AppLanguage language) {
        return contractFile(ownedCustomer(id, language), language);
    }

    private ResponseEntity<byte[]> contractFile(Customer customer, AppLanguage language) {
        if (customer.getContractAttachId() == null) {
            throw new CustomerException(404, messageService.getMessage("customer.contract.not.found", language));
        }
        ResponseEntity<byte[]> result;
        try {
            result = files.open(customer.getContractAttachId());
        } catch (FeignException ex) {
            throw new CustomerException(502, messageService.getMessage("customer.file.download.failed", language));
        }
        if (result == null || !result.getStatusCode().is2xxSuccessful() || result.getBody() == null) {
            throw new CustomerException(502, messageService.getMessage("customer.file.invalid.response", language));
        }
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(customer.getContractContentType()))
                .header(HttpHeaders.CACHE_CONTROL, "private, no-store")
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.inline()
                        .filename(customer.getContractFileName(), StandardCharsets.UTF_8).build().toString())
                .body(result.getBody());
    }

    private Long buyerProfile(AppLanguage language) {
        Long buyerId = SpringSecurityUtil.getProfileId();
        if (buyerId == null || buyerId <= 0) {
            throw new CustomerException(401, messageService.getMessage("customer.profile.required", language));
        }
        return buyerId;
    }

    @Override
    public java.util.List<BuyerContract> myContracts(AppLanguage language) {
        return customers.findByBuyerIdAndDeletedFalseOrderByIdDesc(buyerProfile(language)).stream()
                .map(customer -> {
                    BuyerContract.ContractFile file = customer.getContractAttachId() == null ? null
                            : new BuyerContract.ContractFile(customer.getContractFileName());
                    return new BuyerContract(customer.getId(), customer.getCompany().getName(),
                            customer.getContractNumber(), file);
                }).toList();
    }

    @Override
    public ResponseEntity<byte[]> myContractFile(Long id, AppLanguage language) {
        Customer customer = customers.findByIdAndBuyerIdAndDeletedFalse(id, buyerProfile(language))
                .orElseThrow(() -> new CustomerException(404, messageService.getMessage("customer.not.found", language)));
        return contractFile(customer, language);
    }

    @Override
    @Transactional
    public CustomerResponse linkBuyer(Long id, Long leadId, AppLanguage language) {
        Customer customer = ownedCustomer(id, language);
        bindBuyer(customer, leadId, language);
        return response(customers.saveAndFlush(customer));
    }

    private void bindBuyer(Customer customer, Long leadId, AppLanguage language) {
        var jwt = (JwtAuthenticationToken) SecurityContextHolder.getContext().getAuthentication();
        ApiResponse<CustomerLeadClient.Lead> result;
        try {
            result = leads.get(leadId, "Bearer " + jwt.getToken().getTokenValue());
        } catch (FeignException ex) {
            throw new CustomerException(ex.status() == 404 ? 404 : 502,
                    messageService.getMessage("customer.lead.invalid", language));
        }
        var lead = result == null || !Boolean.TRUE.equals(result.getSuccess()) ? null : result.getData();
        Company company = customer.getCompany();
        if (lead == null || !leadId.equals(lead.id()) || !company.getId().equals(lead.companyId())
                || !company.getOwnerUserId().equals(lead.sellerId()) || lead.buyerId() == null
                || lead.buyerId() <= 0 || lead.buyerId().equals(lead.sellerId())
                || (customer.getBuyerId() != null && !customer.getBuyerId().equals(lead.buyerId()))) {
            throw new CustomerException(409, messageService.getMessage("customer.lead.invalid", language));
        }
        customer.setBuyerId(lead.buyerId());
    }

    private Customer ownedCustomer(Long id, AppLanguage language) {
        Customer customer = customers.findByIdAndDeletedFalse(id)
                .orElseThrow(() -> new CustomerException(404, messageService.getMessage("customer.not.found", language)));
        requireOwner(customer.getCompany(), language);
        return customer;
    }

    private void requireOwner(Company company, AppLanguage language) {
        Long profileId = SpringSecurityUtil.getProfileId();
        if (profileId == null) throw new CustomerException(401, messageService.getMessage("customer.profile.required", language));
        if (!Objects.equals(profileId, company.getOwnerUserId()) || company.getDeletedAt() != null
                || Boolean.TRUE.equals(company.getDeleted()) || Boolean.TRUE.equals(company.getIsBlocked())) {
            throw new CustomerException(403, messageService.getMessage("customer.company.forbidden", language));
        }
    }

    private void attach(Customer customer, MultipartFile file, AppLanguage language) {
        if (file.isEmpty()) throw new CustomerException(400, messageService.getMessage("customer.file.empty", language));
        if (file.getSize() > MAX_CONTRACT_BYTES) throw new CustomerException(413, messageService.getMessage("customer.file.too.large", language));
        String name = Objects.toString(file.getOriginalFilename(), "").replace('\\', '/');
        name = name.substring(name.lastIndexOf('/') + 1).replaceAll("[\\p{Cntrl}]", "_");
        String extension = name.substring(name.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT);
        String contentType = CONTRACT_TYPES.get(extension);
        if (contentType == null || name.length() > 255) {
            throw new CustomerException(400, messageService.getMessage("customer.file.unsupported", language));
        }
        ApiResponse<AttachDto> result;
        try {
            result = files.upload(file, language.name());
        } catch (FeignException ex) {
            int status = ex.status() == 400 ? 400 : ex.status() == 413 ? 413 : 502;
            throw new CustomerException(status, messageService.getMessage("customer.file.upload.failed", language));
        }
        if (result == null || !Boolean.TRUE.equals(result.getSuccess()) || result.getData() == null
                || result.getData().getId() == null || result.getData().getId().isBlank()) {
            throw new CustomerException(502, messageService.getMessage("customer.file.invalid.response", language));
        }
        String newId = result.getData().getId();
        String oldId = customer.getContractAttachId();
        // A remote upload is outside the database transaction. Compensate a rollback,
        // and keep the old file available until replacement has committed.
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCompletion(int status) {
                if (status == STATUS_COMMITTED) {
                    if (oldId != null && !oldId.equals(newId)) deleteFile(oldId, language);
                } else if (status == STATUS_ROLLED_BACK) {
                    deleteFile(newId, language);
                } else {
                    log.warn("Unknown transaction outcome for contract attachment {}; retaining file", newId);
                }
            }
        });
        customer.setContractAttachId(newId);
        customer.setContractFileName(name);
        customer.setContractContentType(contentType);
        customer.setContractSizeBytes(file.getSize());
    }

    private void deleteFile(String id, AppLanguage language) {
        try {
            files.delete(id, language.name());
        } catch (RuntimeException ex) {
            log.warn("Could not clean up customer contract attachment {}", id, ex);
        }
    }

    // PATCHda yuborilmagan STIR saqlanadi. Bo'sh satr rekvizitni tozalaydi.
    private void applyStir(Customer customer, String stir) {
        if (stir == null) {
            return;
        }
        if (stir.isBlank()) {
            customer.setStir(null);
            return;
        }
        customer.setStir(stir.strip());
    }

    private String normalizePhone(String phone) {
        return phone == null || phone.isBlank() ? null : phone.strip();
    }

    private CustomerResponse response(Customer customer) {
        return response(customer, null, false);
    }

    private CustomerResponse response(Customer customer, Costumers debt, boolean debtsAvailable) {
        CustomerResponse.ContractFile contract = customer.getContractAttachId() == null ? null
                : new CustomerResponse.ContractFile(customer.getContractFileName(), customer.getContractContentType(),
                    customer.getContractSizeBytes(), "/api/v1/customers/" + customer.getId() + "/contract");
        Map<Currency, BigDecimal> amountByCurrency = null;
        Long unpaidInvoiceCount = null;
        if (debtsAvailable) {
            amountByCurrency = debt == null ? Map.of() : debt.getAmountByCurrency();
            unpaidInvoiceCount = debt == null ? 0L : debt.getUnpaidInvoiceCount();
        }
        return new CustomerResponse(
                customer.getId(),
                customer.getCompany().getId(),
                customer.getName(),
                customer.getContractNumber(),
                customer.getPhone(),
                customer.getPaymentTermDays(),
                contract,
                customer.getCreatedDate(),
                customer.getModifiedDate(),
                amountByCurrency,
                debt == null ? null : debt.getNearestDueDate(),
                unpaidInvoiceCount,
                customer.getStir(),
                customer.getBuyerId()
            );
    }
}
