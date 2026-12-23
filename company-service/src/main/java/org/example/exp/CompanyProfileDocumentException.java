package org.example.exp;

import lombok.Getter;

@Getter
public class CompanyProfileDocumentException extends RuntimeException {
    private final int status;

    public CompanyProfileDocumentException(int status, String message) {
        super(message);
        this.status = status;
    }
}
