package com.renterp.domain.moveout.controller;

import com.renterp.common.response.ApiResponse;
import com.renterp.domain.auth.security.ResourceAccess;
import com.renterp.domain.moveout.dto.ForceVacateRequest;
import com.renterp.domain.moveout.dto.GenerateSettlementRequest;
import com.renterp.domain.moveout.dto.MoveOutNoticeRequest;
import com.renterp.domain.moveout.dto.MoveOutOptionsResponse;
import com.renterp.domain.moveout.dto.MoveOutResponse;
import com.renterp.domain.moveout.dto.RejectMoveOutRequest;
import com.renterp.domain.moveout.dto.SettlementChargeRequest;
import com.renterp.domain.moveout.dto.SettlementMeterRequest;
import com.renterp.domain.moveout.dto.SettlementResponse;
import com.renterp.domain.moveout.entity.MoveOut.Status;
import com.renterp.domain.moveout.service.MoveOutService;
import com.renterp.domain.moveout.service.SettlementService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/**
 * Move-out (rebuilt in batch 38): the tenant's request, the owner's approval,
 * rejection and Force Vacate, change of mind, and the settlement event and bill.
 */
@RestController
public class MoveOutController {

    private final MoveOutService service;
    private final SettlementService settlements;
    private final ResourceAccess access;

    public MoveOutController(MoveOutService service, SettlementService settlements, ResourceAccess access) {
        this.service = service;
        this.settlements = settlements;
        this.access = access;
    }

    // ── Starting a move-out ─────────────────────────────────────────────────

    /** The date picker: the next 4 cycle ends and the notice period (CR-22). */
    @GetMapping("/api/v1/memberships/{membershipId}/move-out/options")
    public ResponseEntity<ApiResponse<MoveOutOptionsResponse>> options(@PathVariable UUID membershipId) {
        access.membershipSelfOrManager(membershipId);
        return ResponseEntity.ok(ApiResponse.success("Move-out options", service.options(membershipId)));
    }

    /** The tenant asks to move out (an owner using it gives an approved notice). */
    @PostMapping("/api/v1/memberships/{membershipId}/move-out")
    public ResponseEntity<ApiResponse<MoveOutResponse>> notice(@PathVariable UUID membershipId,
                                                               @Valid @RequestBody MoveOutNoticeRequest req) {
        access.membershipSelfOrManager(membershipId);
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResponse.success("Move-out requested", service.giveNotice(membershipId, req)));
    }

    /** Owner Force Vacate (CR-47). */
    @PostMapping("/api/v1/memberships/{membershipId}/force-vacate")
    public ResponseEntity<ApiResponse<MoveOutResponse>> forceVacate(@PathVariable UUID membershipId,
                                                                    @Valid @RequestBody ForceVacateRequest req) {
        access.membership(membershipId, ResourceAccess.Level.WRITE);
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResponse.success("Force Vacate set", service.forceVacate(membershipId, req)));
    }

    @GetMapping("/api/v1/memberships/{membershipId}/move-out")
    public ResponseEntity<ApiResponse<MoveOutResponse>> latest(@PathVariable UUID membershipId) {
        access.membership(membershipId, ResourceAccess.Level.READ);
        return ResponseEntity.ok(ApiResponse.success("Move-out fetched", service.latest(membershipId).orElse(null)));
    }

    @GetMapping("/api/v1/move-outs/{id}")
    public ResponseEntity<ApiResponse<MoveOutResponse>> get(@PathVariable UUID id) {
        access.moveOutRead(id);
        return ResponseEntity.ok(ApiResponse.success("Move-out fetched", service.get(id)));
    }

    // ── Owner decides ───────────────────────────────────────────────────────

    @PostMapping("/api/v1/move-outs/{id}/approve")
    public ResponseEntity<ApiResponse<MoveOutResponse>> approve(@PathVariable UUID id) {
        access.moveOut(id, false);
        return ResponseEntity.ok(ApiResponse.success("Move-out approved", service.approve(id)));
    }

    @PostMapping("/api/v1/move-outs/{id}/reject")
    public ResponseEntity<ApiResponse<MoveOutResponse>> reject(@PathVariable UUID id,
                                                               @Valid @RequestBody(required = false)
                                                               RejectMoveOutRequest req) {
        access.moveOut(id, false);
        return ResponseEntity.ok(ApiResponse.success("Move-out rejected", service.reject(id, req)));
    }

    /**
     * Cancel. The tenant: withdraws a request still waiting, or asks the owner
     * to cancel an approved one (change of mind). The owner: cancels it.
     */
    @PostMapping("/api/v1/move-outs/{id}/cancel")
    public ResponseEntity<ApiResponse<MoveOutResponse>> cancel(@PathVariable UUID id) {
        if (access.isMoveOutTenant(id)) {
            access.moveOutTenantOnly(id);
            return ResponseEntity.ok(ApiResponse.success("Cancel requested", service.requestCancel(id)));
        }
        access.moveOut(id, false);
        return ResponseEntity.ok(ApiResponse.success("Move-out cancelled", service.cancel(id)));
    }

    /** The owner keeps the move-out: the tenant's cancel request is declined. */
    @PostMapping("/api/v1/move-outs/{id}/keep")
    public ResponseEntity<ApiResponse<MoveOutResponse>> keep(@PathVariable UUID id) {
        access.moveOut(id, false);
        return ResponseEntity.ok(ApiResponse.success("Move-out kept", service.declineCancel(id)));
    }

    @GetMapping("/api/v1/properties/{propertyId}/move-outs")
    public ResponseEntity<ApiResponse<List<MoveOutResponse>>> forProperty(
            @PathVariable UUID propertyId, @RequestParam(required = false) Status status) {
        access.property(propertyId, ResourceAccess.Level.READ);
        return ResponseEntity.ok(ApiResponse.success("Move-outs fetched", service.forProperty(propertyId, status)));
    }

    // ── Settlement (CR-48) ──────────────────────────────────────────────────

    @GetMapping("/api/v1/move-outs/{id}/settlement")
    public ResponseEntity<ApiResponse<SettlementResponse>> settlement(@PathVariable UUID id) {
        access.moveOutRead(id);
        return ResponseEntity.ok(ApiResponse.success("Settlement fetched", settlements.view(id)));
    }

    @PostMapping("/api/v1/move-outs/{id}/settlement/meters/{meterId}")
    public ResponseEntity<ApiResponse<SettlementResponse>> closeMeter(@PathVariable UUID id, @PathVariable UUID meterId,
                                                                      @Valid @RequestBody SettlementMeterRequest req) {
        access.moveOut(id, false);
        return ResponseEntity.ok(ApiResponse.success("Meter closed", settlements.setMeter(id, meterId, req)));
    }

    @PostMapping("/api/v1/move-outs/{id}/settlement/charges")
    public ResponseEntity<ApiResponse<SettlementResponse>> addCharge(@PathVariable UUID id,
                                                                     @Valid @RequestBody SettlementChargeRequest req) {
        access.moveOut(id, false);
        return ResponseEntity.ok(ApiResponse.success("Charge added", settlements.addCharge(id, req)));
    }

    @DeleteMapping("/api/v1/move-outs/{id}/settlement/charges/{chargeId}")
    public ResponseEntity<ApiResponse<SettlementResponse>> removeCharge(@PathVariable UUID id,
                                                                        @PathVariable UUID chargeId) {
        access.moveOut(id, false);
        return ResponseEntity.ok(ApiResponse.success("Charge removed", settlements.removeCharge(id, chargeId)));
    }

    /** Makes the settlement bill as a draft for review. */
    @PostMapping("/api/v1/move-outs/{id}/settlement/generate")
    public ResponseEntity<ApiResponse<SettlementResponse>> generate(@PathVariable UUID id,
                                                                    @Valid @RequestBody(required = false)
                                                                    GenerateSettlementRequest req) {
        access.moveOut(id, false);
        return ResponseEntity.ok(ApiResponse.success("Settlement bill made", settlements.generate(id, req)));
    }

    @PostMapping("/api/v1/move-outs/{id}/settlement/discard")
    public ResponseEntity<ApiResponse<SettlementResponse>> discard(@PathVariable UUID id) {
        access.moveOut(id, false);
        return ResponseEntity.ok(ApiResponse.success("Draft discarded", settlements.discard(id)));
    }

    /** Sends the settlement bill: issued once, never edited. */
    @PostMapping("/api/v1/move-outs/{id}/settlement/confirm")
    public ResponseEntity<ApiResponse<SettlementResponse>> confirm(@PathVariable UUID id) {
        access.moveOut(id, false);
        return ResponseEntity.ok(ApiResponse.success("Settlement bill sent", settlements.confirm(id)));
    }
}
