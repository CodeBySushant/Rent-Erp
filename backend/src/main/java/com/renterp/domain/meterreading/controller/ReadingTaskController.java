package com.renterp.domain.meterreading.controller;

import com.renterp.common.response.ApiResponse;
import com.renterp.domain.auth.security.ResourceAccess;
import com.renterp.domain.meterreading.dto.ReadingTaskResponse;
import com.renterp.domain.meterreading.dto.TenantReadingRequest;
import com.renterp.domain.meterreading.service.ReadingTaskService;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/**
 * Batch 36: "Update skipped meter reading" tasks (CR-51). The owner and the
 * newcomer both see them on Home; the newcomer sends a photo, or the owner
 * enters the reading; the owner approves or rejects a tenant's reading.
 */
@RestController
public class ReadingTaskController {

    private final ReadingTaskService service;
    private final ResourceAccess access;

    public ReadingTaskController(ReadingTaskService service, ResourceAccess access) {
        this.service = service;
        this.access = access;
    }

    @GetMapping("/api/v1/properties/{propertyId}/reading-tasks")
    public ResponseEntity<ApiResponse<List<ReadingTaskResponse>>> forProperty(@PathVariable UUID propertyId) {
        access.property(propertyId, ResourceAccess.Level.READ);
        return ResponseEntity.ok(ApiResponse.success("Reading tasks fetched", service.forProperty(propertyId)));
    }

    @GetMapping("/api/v1/me/reading-tasks")
    public ResponseEntity<ApiResponse<List<ReadingTaskResponse>>> mine() {
        return ResponseEntity.ok(ApiResponse.success("Reading tasks fetched", service.mine()));
    }

    /** The newcomer (photo required) or the owner sends the reading; the service checks which. */
    @PostMapping("/api/v1/reading-tasks/{id}/reading")
    public ResponseEntity<ApiResponse<ReadingTaskResponse>> submit(@PathVariable UUID id,
                                                                   @Valid @RequestBody TenantReadingRequest req) {
        return ResponseEntity.ok(ApiResponse.success("Reading sent", service.submit(id, req)));
    }

    @PostMapping("/api/v1/reading-tasks/{id}/approve")
    public ResponseEntity<ApiResponse<ReadingTaskResponse>> approve(@PathVariable UUID id) {
        return ResponseEntity.ok(ApiResponse.success("Reading approved", service.approve(id)));
    }

    /** Batch 37: the reason is optional here, so older apps that send none still work. */
    @PostMapping("/api/v1/reading-tasks/{id}/reject")
    public ResponseEntity<ApiResponse<ReadingTaskResponse>> reject(
            @PathVariable UUID id,
            @RequestBody(required = false) com.renterp.domain.meterreading.dto.RejectReadingRequest req) {
        String reason = req == null ? null : req.getReason();
        return ResponseEntity.ok(ApiResponse.success("Reading rejected", service.reject(id, reason)));
    }
}
