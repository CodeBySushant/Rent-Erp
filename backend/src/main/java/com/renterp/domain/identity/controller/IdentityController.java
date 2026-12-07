package com.renterp.domain.identity.controller;

import com.renterp.common.response.ApiResponse;
import com.renterp.domain.identity.dto.AdminOwnerIdentityResponse;
import com.renterp.domain.identity.dto.IdentityResponse;
import com.renterp.domain.identity.dto.SubmitIdentityRequest;
import com.renterp.domain.identity.service.IdentityService;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** "Verify identity" for the signed-in user (owner or tenant), plus a developer view. */
@RestController
public class IdentityController {

    private final IdentityService service;

    public IdentityController(IdentityService service) {
        this.service = service;
    }

    @GetMapping("/api/v1/me/identity")
    public ResponseEntity<ApiResponse<IdentityResponse>> mine(@RequestParam(required = false) String side) {
        return ResponseEntity.ok(ApiResponse.success("Identity fetched", service.mine(side)));
    }

    @PutMapping("/api/v1/me/identity")
    public ResponseEntity<ApiResponse<IdentityResponse>> submit(@Valid @RequestBody SubmitIdentityRequest req,
                                                                @RequestParam(required = false) String side) {
        return ResponseEntity.ok(ApiResponse.success("Identity saved", service.submit(req, side)));
    }

    /** Batch 33: a verified owner asks to replace their documents (one open request at a time). */
    @PostMapping("/api/v1/me/identity/reverification")
    public ResponseEntity<ApiResponse<IdentityResponse>> requestReverification(
            @Valid @RequestBody(required = false) com.renterp.domain.identity.dto.ReverificationRequestBody body,
            @RequestParam(required = false) String side) {
        return ResponseEntity.ok(ApiResponse.success("Re-verification requested",
                service.requestReverification(body == null ? null : body.reason(), side)));
    }

    /** Batch 33, ADMIN only: re-verification requests; ?status=PENDING for the ones to decide. */
    @GetMapping("/api/v1/admin/identity-reverifications")
    public ResponseEntity<ApiResponse<List<com.renterp.domain.identity.dto.AdminReverificationResponse>>> adminReverifications(
            @RequestParam(required = false) String status,
            @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "50") int size) {
        return ResponseEntity.ok(ApiResponse.success("Re-verification requests fetched",
                service.adminReverifications(status, page, size)));
    }

    @PostMapping("/api/v1/admin/identity-reverifications/{id}/approve")
    public ResponseEntity<ApiResponse<com.renterp.domain.identity.dto.AdminReverificationResponse>> approveReverification(
            @PathVariable java.util.UUID id,
            @Valid @RequestBody(required = false) com.renterp.domain.identity.dto.ReverificationDecisionBody body) {
        return ResponseEntity.ok(ApiResponse.success("Re-verification approved",
                service.decideReverification(id, true, body == null ? null : body.note())));
    }

    @PostMapping("/api/v1/admin/identity-reverifications/{id}/reject")
    public ResponseEntity<ApiResponse<com.renterp.domain.identity.dto.AdminReverificationResponse>> rejectReverification(
            @PathVariable java.util.UUID id,
            @Valid @RequestBody(required = false) com.renterp.domain.identity.dto.ReverificationDecisionBody body) {
        return ResponseEntity.ok(ApiResponse.success("Re-verification rejected",
                service.decideReverification(id, false, body == null ? null : body.note())));
    }

    /**
     * ADMIN only (H6): tenant identity submissions with full ID numbers and photo
     * file ids. ?status=PENDING lists the ones waiting for review.
     */
    @GetMapping("/api/v1/admin/tenant-kyc")
    public ResponseEntity<ApiResponse<List<com.renterp.domain.identity.dto.AdminTenantKycResponse>>> adminTenantKyc(
            @RequestParam(required = false) String status,
            @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "50") int size) {
        return ResponseEntity.ok(ApiResponse.success("Tenant identities fetched",
                service.adminTenantKyc(status, page, size)));
    }

    /** ADMIN only: stored owner identities with full ID numbers. */
    @GetMapping("/api/v1/admin/owner-identities")
    public ResponseEntity<ApiResponse<List<AdminOwnerIdentityResponse>>> adminList(
            @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "50") int size) {
        return ResponseEntity.ok(ApiResponse.success("Owner identities fetched", service.adminList(page, size)));
    }
}
