package com.renterp.domain.tenantfinance.controller;

import com.renterp.common.response.ApiResponse;
import com.renterp.domain.auth.security.ResourceAccess;
import com.renterp.domain.tenantfinance.dto.DepositRefundDecisionRequest;
import com.renterp.domain.tenantfinance.dto.DepositRefundRequest;
import com.renterp.domain.tenantfinance.dto.DepositRefundResponse;
import com.renterp.domain.tenantfinance.service.DepositRefundService;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/** Batch 38: deposit refunds - the owner starts one, the tenant approves or rejects it (CR-24, CR-28). */
@RestController
public class DepositRefundController {

    private final DepositRefundService service;
    private final ResourceAccess access;

    public DepositRefundController(DepositRefundService service, ResourceAccess access) {
        this.service = service;
        this.access = access;
    }

    @GetMapping("/api/v1/memberships/{membershipId}/deposit-refunds")
    public ResponseEntity<ApiResponse<DepositRefundResponse>> list(@PathVariable UUID membershipId) {
        access.membership(membershipId, ResourceAccess.Level.READ);
        return ResponseEntity.ok(ApiResponse.success("Refunds fetched", service.forMembership(membershipId)));
    }

    @PostMapping("/api/v1/memberships/{membershipId}/deposit-refunds")
    public ResponseEntity<ApiResponse<DepositRefundResponse>> start(@PathVariable UUID membershipId,
                                                                    @Valid @RequestBody DepositRefundRequest req) {
        access.membership(membershipId, ResourceAccess.Level.WRITE);
        return ResponseEntity.ok(ApiResponse.success("Refund sent to the tenant", service.start(membershipId, req)));
    }

    @PostMapping("/api/v1/deposit-refunds/{id}/approve")
    public ResponseEntity<ApiResponse<DepositRefundResponse>> approve(@PathVariable UUID id) {
        access.depositRefundTenant(id);
        return ResponseEntity.ok(ApiResponse.success("Refund approved", service.approve(id)));
    }

    @PostMapping("/api/v1/deposit-refunds/{id}/reject")
    public ResponseEntity<ApiResponse<DepositRefundResponse>> reject(@PathVariable UUID id,
                                                                     @Valid @RequestBody(required = false)
                                                                     DepositRefundDecisionRequest req) {
        access.depositRefundTenant(id);
        return ResponseEntity.ok(ApiResponse.success("Refund rejected", service.reject(id, req)));
    }
}
