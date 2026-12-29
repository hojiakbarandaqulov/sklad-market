package org.example.controller;


import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.example.dto.ApiResponse;
import org.example.dto.order.*;
import org.example.enums.AppLanguage;
import org.example.service.OrderSaleService;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/orders")
public class OrderSaleController {
    private final OrderSaleService service;

    @GetMapping("/my-debts")
    @PreAuthorize("hasAnyRole('BUYER','SELLER')")
    public ApiResponse<java.util.List<OrderPaymentsResponse>> myDebts(
            @RequestHeader(value = "Accept-Language", defaultValue = "UZ") AppLanguage language) {
        return ApiResponse.successResponse(service.myDebts(language));
    }

    @GetMapping("/payment-claims/pending")
    @PreAuthorize("hasRole('SELLER')")
    public ApiResponse<java.util.List<OrderPaymentsResponse>> pendingReviews(@RequestParam Long companyId,
            @RequestHeader(value = "Accept-Language", defaultValue = "UZ") AppLanguage language) {
        return ApiResponse.successResponse(service.pendingReviews(companyId, language));
    }

    @PostMapping(value = "/{id}/payment-claims", consumes = "multipart/form-data")
    @PreAuthorize("hasAnyRole('BUYER','SELLER')")
    public ApiResponse<OrderPaymentsResponse> submit(@PathVariable Long id,
            @Valid @ModelAttribute BuyerPaymentRequest request,
            @RequestHeader(value = "Accept-Language", defaultValue = "UZ") AppLanguage language) {
        return ApiResponse.successResponse(service.submitPayment(id, request, language));
    }

    @PostMapping("/{id}/payment-claims/{paymentId}/review")
    @PreAuthorize("hasRole('SELLER')")
    public ApiResponse<OrderPaymentsResponse> review(@PathVariable Long id, @PathVariable Long paymentId,
            @Valid @RequestBody BuyerPaymentRequest.Review request,
            @RequestHeader(value = "Accept-Language", defaultValue = "UZ") AppLanguage language) {
        return ApiResponse.successResponse(service.reviewPayment(id, paymentId, request, language));
    }

    @GetMapping("/{id}/payment-claims/{paymentId}/receipts/{index}")
    @PreAuthorize("hasAnyRole('BUYER','SELLER')")
    public org.springframework.http.ResponseEntity<byte[]> receipt(@PathVariable Long id,
            @PathVariable Long paymentId, @PathVariable int index,
            @RequestHeader(value = "Accept-Language", defaultValue = "UZ") AppLanguage language) {
        return service.receipt(id, paymentId, index, language);
    }

    @GetMapping("/{id}/payments")
    @PreAuthorize("hasAnyRole('BUYER','SELLER')")
    public ApiResponse<OrderPaymentsResponse> payments(@PathVariable Long id,
            @RequestHeader(value = "Accept-Language", defaultValue = "UZ") AppLanguage language) {
        return ApiResponse.successResponse(service.payments(id, language));
    }

    @PostMapping("/{id}/payments")
    @PreAuthorize("hasRole('SELLER')")
    public ApiResponse<OrderPaymentsResponse> addPayment(@PathVariable Long id,
            @Valid @RequestBody OrderPaymentRequest request,
            @RequestHeader("Authorization") String authorization,
            @RequestHeader(value = "Accept-Language", defaultValue = "UZ") AppLanguage language) {
        return ApiResponse.successResponse(service.addPayment(id, request, authorization, language));
    }

    @GetMapping("/{id}/checkout")
    @PreAuthorize("hasRole('SELLER')")
    public ApiResponse<CheckoutResponse> checkout(@PathVariable Long id, @RequestParam(required = false) Long customerId,
                                                           @RequestHeader("Authorization") String auth,
                                                           @RequestHeader(value = "Accept-Language", defaultValue = "UZ") AppLanguage language) {
        return ApiResponse.successResponse(service.checkout(id, customerId, auth, language));
    }

    @PostMapping("/{id}/complete-sale")
    @PreAuthorize("hasRole('SELLER')")
    public ApiResponse<InvoiceResponse> complete(@PathVariable Long id, @Valid @RequestBody SaleRequest request,
                                                 @RequestHeader("Authorization") String auth,
                                                 @RequestHeader(value = "Accept-Language", defaultValue = "UZ") AppLanguage language) {
        return ApiResponse.successResponse(service.complete(id, request, auth, language));
    }

    @GetMapping("/{id}/invoice")
    @PreAuthorize("hasAnyRole('BUYER','SELLER')")
    public ApiResponse<InvoiceResponse> invoice(@PathVariable Long id,
                                                @RequestHeader(value = "Accept-Language", defaultValue = "UZ") AppLanguage language) {
        return ApiResponse.successResponse(service.invoice(id, language));
    }
}
