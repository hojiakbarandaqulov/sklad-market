package org.example.exp.handle;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.example.controller.CompanyProfileDocumentController;
import org.example.enums.AppLanguage;
import org.example.exp.CompanyProfileDocumentException;
import org.example.service.ResourceBundleService;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.*;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;
import java.util.*;

@Slf4j
@RequiredArgsConstructor
@Order(Ordered.HIGHEST_PRECEDENCE)
@RestControllerAdvice(assignableTypes = CompanyProfileDocumentController.class)
public class CompanyProfileDocumentExceptionHandler extends ResponseEntityExceptionHandler {
    private final ResourceBundleService messages;

    @ExceptionHandler(CompanyProfileDocumentException.class)
    ResponseEntity<Object> documentError(CompanyProfileDocumentException ex) {
        return response(ex.getStatus(), ex.getMessage(), Map.of());
    }

    @ExceptionHandler(AccessDeniedException.class)
    ResponseEntity<Object> forbidden(AccessDeniedException ex) {
        return response(403, message("forbidden"), Map.of());
    }

    @ExceptionHandler(AuthenticationException.class)
    ResponseEntity<Object> unauthorized(AuthenticationException ex) {
        return response(401, message("unauthorized"), Map.of());
    }

    @Override
    protected ResponseEntity<Object> handleMethodArgumentNotValid(MethodArgumentNotValidException ex,
            HttpHeaders headers, HttpStatusCode status, WebRequest request) {
        Map<String, String> errors = new LinkedHashMap<>();
        ex.getBindingResult().getFieldErrors().forEach(field ->
                errors.putIfAbsent(field.getField(), message("request.invalid")));
        return response(400, message("request.invalid"), errors);
    }

    @Override
    protected ResponseEntity<Object> handleMaxUploadSizeExceededException(MaxUploadSizeExceededException ex,
            HttpHeaders headers, HttpStatusCode status, WebRequest request) {
        return response(413, message("file.too.large"), Map.of());
    }

    @Override
    protected ResponseEntity<Object> handleExceptionInternal(Exception ex, Object body, HttpHeaders headers,
            HttpStatusCode status, WebRequest request) {
        var response = response(status.value(), message("request.invalid"), Map.of());
        return new ResponseEntity<>(response.getBody(), headers, status);
    }

    @ExceptionHandler(RuntimeException.class)
    ResponseEntity<Object> unexpected(RuntimeException ex) {
        String traceId = UUID.randomUUID().toString();
        log.error("Company profile document error, trace_id={}", traceId, ex);
        return ResponseEntity.internalServerError().body(Map.of("success", false,
                "message", message("internal.error"), "errors", Map.of(), "trace_id", traceId));
    }

    private ResponseEntity<Object> response(int status, String message, Map<String, String> errors) {
        return ResponseEntity.status(status).body(Map.of("success", false, "message", message,
                "errors", errors, "trace_id", UUID.randomUUID().toString()));
    }

    private String message(String code) {
        AppLanguage language = AppLanguage.UZ;
        if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes) {
            try {
                language = AppLanguage.valueOf(Objects.toString(
                        attributes.getRequest().getHeader(HttpHeaders.ACCEPT_LANGUAGE), "UZ").toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException ignored) {
                // Boshqa til qiymatlari uchun UZ ishlatiladi.
            }
        }
        return messages.getMessage("profile.document." + code, language);
    }
}
