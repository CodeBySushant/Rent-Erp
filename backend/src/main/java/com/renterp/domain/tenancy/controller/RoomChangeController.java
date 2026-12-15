package com.renterp.domain.tenancy.controller;

import com.renterp.common.exception.ApiException;
import com.renterp.common.response.ApiResponse;
import com.renterp.domain.auth.security.ResourceAccess;
import com.renterp.domain.tenancy.dto.RoomChangeRequest;
import com.renterp.domain.tenancy.dto.RoomChangeResponse;
import com.renterp.domain.tenancy.entity.RoomChange;
import com.renterp.domain.tenancy.service.RoomChangeService;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

/** Batch 39: room change (owner) and the room-change card (owner and tenant). */
@RestController
public class RoomChangeController {

    private final RoomChangeService service;
    private final ResourceAccess access;

    public RoomChangeController(RoomChangeService service, ResourceAccess access) {
        this.service = service;
        this.access = access;
    }

    // ── POST /api/v1/memberships/{membershipId}/room-changes ─────────────────────
    @PostMapping("/api/v1/memberships/{membershipId}/room-changes")
    public ResponseEntity<ApiResponse<RoomChangeResponse>> change(@PathVariable UUID membershipId,
                                                                  @Valid @RequestBody RoomChangeRequest req) {
        access.membership(membershipId, ResourceAccess.Level.WRITE);
        return ResponseEntity.ok(ApiResponse.success("Rooms changed", service.change(membershipId, req)));
    }

    // ── GET /api/v1/memberships/{membershipId}/room-changes ──────────────────────
    @GetMapping("/api/v1/memberships/{membershipId}/room-changes")
    public ResponseEntity<ApiResponse<List<RoomChangeResponse>>> list(@PathVariable UUID membershipId) {
        access.membership(membershipId, ResourceAccess.Level.READ);
        return ResponseEntity.ok(ApiResponse.success("Room changes", service.forMembership(membershipId)));
    }

    // ── GET /api/v1/room-changes/{id} ─────────────────────────────────────────────
    @GetMapping("/api/v1/room-changes/{id}")
    public ResponseEntity<ApiResponse<RoomChangeResponse>> get(@PathVariable UUID id) {
        RoomChange rc = service.find(id)
                .orElseThrow(() -> ApiException.notFound("ROOM_CHANGE_NOT_FOUND", "Room change not found."));
        access.membership(rc.getMembershipId(), ResourceAccess.Level.READ);
        return ResponseEntity.ok(ApiResponse.success("Room change", service.get(id)));
    }
}
