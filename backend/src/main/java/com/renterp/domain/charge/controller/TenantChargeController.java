package com.renterp.domain.charge.controller;

import com.renterp.common.response.ApiResponse;
import com.renterp.domain.auth.security.ResourceAccess;
import com.renterp.domain.charge.dto.SetTenantChargesRequest;
import com.renterp.domain.charge.dto.TenantChargeResponse;
import com.renterp.domain.charge.service.TenantChargeService;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

/** Which of the property's charges a tenant pays (V35). */
@RestController
public class TenantChargeController {

    private final TenantChargeService service;
    private final ResourceAccess access;

    public TenantChargeController(TenantChargeService service, ResourceAccess access) {
        this.service = service;
        this.access = access;
    }

    @GetMapping("/api/v1/memberships/{mid}/charges")
    public ResponseEntity<ApiResponse<List<TenantChargeResponse>>> list(@PathVariable UUID mid) {
        access.membership(mid, ResourceAccess.Level.READ);
        return ResponseEntity.ok(ApiResponse.success("Charges fetched", service.list(mid)));
    }

    @PutMapping("/api/v1/memberships/{mid}/charges")
    public ResponseEntity<ApiResponse<List<TenantChargeResponse>>> set(@PathVariable UUID mid,
                                                                      @Valid @RequestBody SetTenantChargesRequest req) {
        access.membership(mid, ResourceAccess.Level.WRITE);
        return ResponseEntity.ok(ApiResponse.success("Charges saved", service.set(mid, req.getExcludedChargeIds())));
    }
}
