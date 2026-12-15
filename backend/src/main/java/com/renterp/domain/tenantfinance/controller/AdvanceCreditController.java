package com.renterp.domain.tenantfinance.controller;

import com.renterp.common.response.ApiResponse;
import com.renterp.domain.auth.security.ResourceAccess;
import com.renterp.domain.tenantfinance.dto.AdvanceCreditRequest;
import com.renterp.domain.tenantfinance.dto.AdvanceCreditResponse;
import com.renterp.domain.tenantfinance.service.AdvanceCreditService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Batch 41 (CR-44): advance credit - money paid ahead, outside a bill. */
@RestController
public class AdvanceCreditController {

    private final AdvanceCreditService service;
    private final ResourceAccess access;

    public AdvanceCreditController(AdvanceCreditService service, ResourceAccess access) {
        this.service = service;
        this.access = access;
    }

    /** The tenant records advance paid (waits for the owner), or the owner records it (approved). */
    @PostMapping("/api/v1/memberships/{mid}/advance-credits")
    public ResponseEntity<ApiResponse<AdvanceCreditResponse>> record(@PathVariable UUID mid,
                                                                     @Valid @RequestBody AdvanceCreditRequest req) {
        boolean byTenant = access.isOwnMembership(mid);
        if (!byTenant) {
            access.membership(mid, ResourceAccess.Level.WRITE);
        }
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResponse.success("Advance recorded", service.record(mid, req, byTenant)));
    }

    @GetMapping("/api/v1/memberships/{mid}/advance-credits")
    public ResponseEntity<ApiResponse<AdvanceCreditResponse.Summary>> list(@PathVariable UUID mid) {
        access.membership(mid, ResourceAccess.Level.READ);
        return ResponseEntity.ok(ApiResponse.success("Advance credit fetched", service.forMembership(mid)));
    }

    /** Owner: tenants' advance records waiting for a decision. */
    @GetMapping("/api/v1/properties/{propertyId}/advance-credits/pending")
    public ResponseEntity<ApiResponse<List<AdvanceCreditResponse>>> pending(@PathVariable UUID propertyId) {
        access.property(propertyId, ResourceAccess.Level.READ);
        return ResponseEntity.ok(ApiResponse.success("Waiting advance fetched",
                service.pendingForProperty(propertyId)));
    }

    @PostMapping("/api/v1/advance-credits/{id}/approve")
    public ResponseEntity<ApiResponse<AdvanceCreditResponse>> approve(@PathVariable UUID id) {
        access.membership(service.membershipOf(id), ResourceAccess.Level.WRITE);
        return ResponseEntity.ok(ApiResponse.success("Advance approved", service.approve(id)));
    }

    @PostMapping("/api/v1/advance-credits/{id}/reject")
    public ResponseEntity<ApiResponse<AdvanceCreditResponse>> reject(@PathVariable UUID id,
                                                                     @RequestBody(required = false)
                                                                     Map<String, String> body) {
        access.membership(service.membershipOf(id), ResourceAccess.Level.WRITE);
        return ResponseEntity.ok(ApiResponse.success("Advance rejected",
                service.reject(id, body == null ? null : body.get("reason"))));
    }

    /** The tenant takes back their own record while it waits. */
    @PostMapping("/api/v1/advance-credits/{id}/cancel")
    public ResponseEntity<ApiResponse<AdvanceCreditResponse>> cancel(@PathVariable UUID id) {
        if (!access.isOwnMembership(service.membershipOf(id))) {
            throw com.renterp.common.exception.ApiException.forbidden("Only the tenant who sent it can cancel it.");
        }
        return ResponseEntity.ok(ApiResponse.success("Advance cancelled", service.cancel(id)));
    }
}
