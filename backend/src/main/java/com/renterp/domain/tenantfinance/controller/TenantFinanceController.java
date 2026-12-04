package com.renterp.domain.tenantfinance.controller;

import com.renterp.domain.auth.security.ResourceAccess;
import com.renterp.common.response.ApiResponse;
import com.renterp.domain.tenantfinance.dto.*;
import com.renterp.domain.tenantfinance.service.*;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

// Everything TenantFinance touches is namespaced under a membership — deposits, advance
// rent, opening balance, and rent increments all belong to a specific tenancy. Top-level
// GET /{id} endpoints for advance-rent and rent-increments are added for cross-membership
// lookups (e.g. from billing).
@RestController
public class TenantFinanceController {

    private final TenantDepositService depositService;
    private final TenantAdvanceRentService advanceService;
    private final TenantOpeningBalanceService openingBalanceService;
    private final RentIncrementService rentIncrementService;
    private final AdvanceLedgerService advanceLedgerService;
    private final com.renterp.domain.tenantfinance.service.DepositLedgerService depositLedgerService;

    private final ResourceAccess access;

    public TenantFinanceController(ResourceAccess access,
            TenantDepositService depositService,
                                    TenantAdvanceRentService advanceService,
                                    TenantOpeningBalanceService openingBalanceService,
                                    RentIncrementService rentIncrementService,
                                    AdvanceLedgerService advanceLedgerService,
                                    com.renterp.domain.tenantfinance.service.DepositLedgerService depositLedgerService) {
        this.access = access;
        this.depositLedgerService = depositLedgerService;
        this.depositService = depositService;
        this.advanceService = advanceService;
        this.openingBalanceService = openingBalanceService;
        this.rentIncrementService = rentIncrementService;
        this.advanceLedgerService = advanceLedgerService;
    }

    // ── Deposit — one per membership ─────────────────────────

    @PostMapping("/api/v1/memberships/{mid}/deposit")
    public ResponseEntity<ApiResponse<DepositResponse>> createDeposit(@PathVariable UUID mid,
                                                                       @Valid @RequestBody CreateDepositRequest req) {
        access.membership(mid, ResourceAccess.Level.WRITE);
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResponse.success("Deposit recorded", depositService.create(mid, req)));
    }

    @GetMapping("/api/v1/memberships/{mid}/deposit")
    public ResponseEntity<ApiResponse<DepositResponse>> getDeposit(@PathVariable UUID mid) {
        access.membership(mid, ResourceAccess.Level.READ);
        return ResponseEntity.ok(ApiResponse.success("Deposit fetched", depositService.get(mid)));
    }

    // Correction path only — amount/receivedAtBs/notes. Status transitions (REFUNDED_*,
    // FORFEITED, APPLIED_TO_BALANCE) are Vacancy's concern (Phase 7).
    @PutMapping("/api/v1/memberships/{mid}/deposit")
    public ResponseEntity<ApiResponse<DepositResponse>> updateDeposit(@PathVariable UUID mid,
                                                                       @Valid @RequestBody UpdateDepositRequest req) {
        access.membership(mid, ResourceAccess.Level.WRITE);
        return ResponseEntity.ok(ApiResponse.success("Deposit updated", depositService.update(mid, req)));
    }

    // ── Deposit screen (V37): history, money received later, corrections ──

    @GetMapping("/api/v1/memberships/{mid}/deposit-ledger")
    public ResponseEntity<ApiResponse<com.renterp.domain.tenantfinance.dto.DepositLedgerResponse>> depositLedger(
            @PathVariable UUID mid) {
        access.membership(mid, ResourceAccess.Level.READ);
        return ResponseEntity.ok(ApiResponse.success("Deposit fetched", depositLedgerService.ledger(mid)));
    }

    @PostMapping("/api/v1/memberships/{mid}/deposit-payments")
    public ResponseEntity<ApiResponse<com.renterp.domain.tenantfinance.dto.DepositLedgerResponse>> depositPayment(
            @PathVariable UUID mid, @Valid @RequestBody com.renterp.domain.tenantfinance.dto.DepositChangeRequest req) {
        access.membership(mid, ResourceAccess.Level.WRITE);
        return ResponseEntity.ok(ApiResponse.success("Deposit received", depositLedgerService.addPayment(mid, req)));
    }

    @PostMapping("/api/v1/memberships/{mid}/deposit-correction")
    public ResponseEntity<ApiResponse<com.renterp.domain.tenantfinance.dto.DepositLedgerResponse>> depositCorrection(
            @PathVariable UUID mid, @Valid @RequestBody com.renterp.domain.tenantfinance.dto.DepositChangeRequest req) {
        access.membership(mid, ResourceAccess.Level.WRITE);
        return ResponseEntity.ok(ApiResponse.success("Deposit corrected", depositLedgerService.correct(mid, req)));
    }

    @PutMapping("/api/v1/memberships/{mid}/deposit-agreed")
    public ResponseEntity<ApiResponse<com.renterp.domain.tenantfinance.dto.DepositLedgerResponse>> depositAgreed(
            @PathVariable UUID mid, @Valid @RequestBody com.renterp.domain.tenantfinance.dto.DepositChangeRequest req) {
        access.membership(mid, ResourceAccess.Level.WRITE);
        return ResponseEntity.ok(ApiResponse.success("Agreed deposit saved", depositLedgerService.setAgreed(mid, req)));
    }

    // ── Advance rent — multiple per membership ────────────────

    @PostMapping("/api/v1/memberships/{mid}/advance-rent")
    public ResponseEntity<ApiResponse<AdvanceRentResponse>> createAdvance(@PathVariable UUID mid,
                                                                           @Valid @RequestBody CreateAdvanceRentRequest req) {
        access.membership(mid, ResourceAccess.Level.WRITE);
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResponse.success("Advance rent recorded", advanceService.create(mid, req)));
    }

    @GetMapping("/api/v1/memberships/{mid}/advance-rent")
    public ResponseEntity<ApiResponse<List<AdvanceRentResponse>>> listAdvance(@PathVariable UUID mid) {
        access.membership(mid, ResourceAccess.Level.READ);
        return ResponseEntity.ok(ApiResponse.success("Advance rent fetched", advanceService.listForMembership(mid)));
    }

    /** Advance history: received, used on bills, refunded, and the unused balance (V34). */
    @GetMapping("/api/v1/memberships/{mid}/advance-ledger")
    public ResponseEntity<ApiResponse<AdvanceLedgerResponse>> advanceLedger(@PathVariable UUID mid) {
        access.membership(mid, ResourceAccess.Level.READ);
        return ResponseEntity.ok(ApiResponse.success("Advance ledger fetched", advanceLedgerService.ledger(mid)));
    }

    @GetMapping("/api/v1/advance-rent/{id}")
    public ResponseEntity<ApiResponse<AdvanceRentResponse>> getAdvanceById(@PathVariable UUID id) {
        access.advanceRent(id, ResourceAccess.Level.READ);
        return ResponseEntity.ok(ApiResponse.success("Advance rent fetched", advanceService.getById(id)));
    }

    // ── Opening balance — one per membership, immutable ───────

    @PostMapping("/api/v1/memberships/{mid}/opening-balance")
    public ResponseEntity<ApiResponse<OpeningBalanceResponse>> createOpening(@PathVariable UUID mid,
                                                                              @Valid @RequestBody CreateOpeningBalanceRequest req) {
        access.membership(mid, ResourceAccess.Level.WRITE);
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResponse.success("Opening balance recorded", openingBalanceService.create(mid, req)));
    }

    @GetMapping("/api/v1/memberships/{mid}/opening-balance")
    public ResponseEntity<ApiResponse<OpeningBalanceResponse>> getOpening(@PathVariable UUID mid) {
        access.membership(mid, ResourceAccess.Level.READ);
        return ResponseEntity.ok(ApiResponse.success("Opening balance fetched", openingBalanceService.get(mid)));
    }

    // ── Rent increments (§14.3 T14) ──────────────────────────

    // Atomic: append the row + update the referenced room_assignment.monthly_rent.
    @PostMapping("/api/v1/memberships/{mid}/rent-increments")
    public ResponseEntity<ApiResponse<RentIncrementResponse>> applyIncrement(@PathVariable UUID mid,
                                                                              @Valid @RequestBody CreateRentIncrementRequest req) {
        access.membership(mid, ResourceAccess.Level.WRITE);
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResponse.success("Rent increment recorded", rentIncrementService.apply(mid, req)));
    }

    @GetMapping("/api/v1/memberships/{mid}/rent-increments")
    public ResponseEntity<ApiResponse<List<RentIncrementResponse>>> listIncrements(@PathVariable UUID mid) {
        access.membership(mid, ResourceAccess.Level.READ);
        return ResponseEntity.ok(ApiResponse.success("Rent increments fetched",
                rentIncrementService.listForMembership(mid)));
    }

    @GetMapping("/api/v1/rent-increments/{id}")
    public ResponseEntity<ApiResponse<RentIncrementResponse>> getIncrementById(@PathVariable UUID id) {
        access.rentIncrement(id, ResourceAccess.Level.READ);
        return ResponseEntity.ok(ApiResponse.success("Rent increment fetched", rentIncrementService.getById(id)));
    }
}
