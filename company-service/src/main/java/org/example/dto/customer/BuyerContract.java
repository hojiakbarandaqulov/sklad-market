package org.example.dto.customer;

public record BuyerContract(Long id, String companyName, String contractNumber, ContractFile contractFile) {
    public record ContractFile(String fileName) {}
}
