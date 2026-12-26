package org.example.controller;

import org.example.ai.error.AiChatException;
import org.example.ai.error.AiErrorCode;
import org.example.ai.gateway.GatewayNotFoundException;
import org.example.ai.guardrail.RpmRateLimiter;
import org.example.ai.tender.TenderService;
import org.example.ai.tool.ToolExecutionContext;
import org.example.dto.ApiResponse;
import org.example.security.AiSecurityUtil;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/ai/seller/tenders")
@PreAuthorize("hasRole('SELLER')")
public class TenderController {
    public record Action(Boolean saved) {}

    private final TenderService tenders;
    private final RpmRateLimiter limiter;

    public TenderController(TenderService tenders, RpmRateLimiter limiter) {
        this.tenders = tenders;
        this.limiter = limiter;
    }

    @GetMapping
    public ApiResponse<TenderService.Feed> feed(@RequestParam(defaultValue = "") String q,
            @RequestParam(defaultValue = "matched") String scope) {
        return ApiResponse.successResponse(tenders.search(context(false), q, scope));
    }

    @GetMapping("/unread")
    public ApiResponse<Integer> unread() {
        return ApiResponse.successResponse(tenders.unread(context(false)));
    }

    @PutMapping("/{id}")
    public ApiResponse<Boolean> view(@PathVariable long id, @RequestBody(required = false) Action action) {
        if (action == null) throw new IllegalArgumentException("Action is required");
        return ApiResponse.successResponse(tenders.view(context(false), id, action.saved()));
    }

    @PutMapping("/sms")
    public ApiResponse<Boolean> consent(@RequestParam boolean enabled) {
        tenders.consent(context(false), enabled);
        return ApiResponse.successResponse(enabled);
    }

    private ToolExecutionContext context(boolean refresh) {
        String sub = AiSecurityUtil.requireSub();
        if (!limiter.tryConsume("tenders:" + sub, 45)
                || (refresh && !limiter.tryConsume("tenders-refresh:" + sub, 6))) {
            throw new AiChatException(AiErrorCode.RATE_LIMITED, "Please try again later.");
        }
        return new ToolExecutionContext(null, sub, AiSecurityUtil.requireBearerToken(),
                AiSecurityUtil.currentRoleSet(), "ru");
    }

    @ExceptionHandler(GatewayNotFoundException.class)
    @ResponseStatus(HttpStatus.FORBIDDEN)
    public ApiResponse<Void> unavailable() {
        return ApiResponse.errorResponse("Warehouse access unavailable");
    }
}
