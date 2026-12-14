package org.example.dto.customer;

import org.example.dto.orderInternal.CustomerAccountResponse;

public record CustomerDetailsResponse(CustomerResponse customer, CustomerAccountResponse account) {}
