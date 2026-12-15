package com.renterp.domain.billing.dto;

import com.renterp.domain.billing.entity.TenantBill;
import lombok.Getter;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Getter
public class TenantBillResponse {

    private final UUID id;
    private final UUID billingRunId;
    private final UUID propertyId;
    private final UUID membershipId;
    private final String billingMonthBs;
    private final String periodStartBs;
    private final String periodEndBs;
    private final int daysOccupied;
    private final int daysInPeriod;
    private final boolean prorated;

    private final BigDecimal rentAmount;
    private final BigDecimal electricityAmount;
    private final BigDecimal waterAmount;
    private final BigDecimal chargesAmount;
    private final BigDecimal penaltyAmount;
    private final BigDecimal adjustmentsAmount;
    private final BigDecimal advanceAppliedAmount;
    /** Batch 41 (CR-44, CR-15): advance credit that paid the bill, and the deposit shortfall. */
    private final BigDecimal creditAppliedAmount;
    private final BigDecimal creditToDepositAmount;
    private final boolean finalBill;
    /** Batch 38: a move-out's settlement bill, shown as "Settlement bill" (CR-13). */
    private final boolean settlement;
    private final UUID moveOutId;
    private final BigDecimal previousBalance;
    private final BigDecimal subtotal;
    private final BigDecimal tdsAmount;
    private final BigDecimal roundingAdjustment;
    private final BigDecimal totalDue;
    private final BigDecimal amountPaid;
    private final BigDecimal balanceDue;
    private final String paymentStatus;

    // Batch 32: carry-forward. carriedInAmount - unpaid money from older bills
    // inside totalDue; newCharges - this month's own charges (totalDue without it);
    // carriedTo* - this bill's balance was moved to that bill.
    private final BigDecimal carriedInAmount;
    private final BigDecimal newCharges;
    private final UUID carriedToBillId;
    private final BigDecimal carriedOutAmount;
    private final String carriedToMonthBs;

    private final List<BillLineItem> lineItems;
    private final String status;
    private final String generatedAtBs;
    private final short gracePeriodDays;
    private final String dueDateBs;
    private final String notes;
    private final UUID supersedesBillId;
    private final UUID supersededByBillId;
    private final Instant createdAt;
    private final Instant updatedAt;

    private TenantBillResponse(TenantBill b, String carriedToMonthBs) {
        this.id = b.getId();
        this.billingRunId = b.getBillingRunId();
        this.propertyId = b.getPropertyId();
        this.membershipId = b.getMembershipId();
        this.billingMonthBs = b.getBillingMonthBs();
        this.periodStartBs = b.getPeriodStartBs();
        this.periodEndBs = b.getPeriodEndBs();
        this.daysOccupied = b.getDaysOccupied();
        this.daysInPeriod = b.getDaysInPeriod();
        this.prorated = b.isProrated();
        this.rentAmount = b.getRentAmount();
        this.electricityAmount = b.getElectricityAmount();
        this.waterAmount = b.getWaterAmount();
        this.chargesAmount = b.getChargesAmount();
        this.penaltyAmount = b.getPenaltyAmount();
        this.adjustmentsAmount = b.getAdjustmentsAmount();
        this.advanceAppliedAmount = b.getAdvanceAppliedAmount();
        this.creditAppliedAmount = b.getCreditAppliedAmount();
        this.creditToDepositAmount = b.getCreditToDepositAmount();
        this.finalBill = b.isFinalBill();
        this.settlement = b.isSettlement();
        this.moveOutId = b.getMoveOutId();
        this.previousBalance = b.getPreviousBalance();
        this.subtotal = b.getSubtotal();
        this.tdsAmount = b.getTdsAmount();
        this.roundingAdjustment = b.getRoundingAdjustment();
        this.totalDue = b.getTotalDue();
        this.amountPaid = b.getAmountPaid();
        this.balanceDue = b.getBalanceDue();
        this.paymentStatus = b.getPaymentStatus().name();
        this.carriedInAmount = b.getCarriedInAmount();
        this.newCharges = b.newCharges();
        this.carriedToBillId = b.getCarriedToBillId();
        this.carriedOutAmount = b.getCarriedOutAmount();
        this.carriedToMonthBs = carriedToMonthBs;
        this.lineItems = b.getLineItems();
        this.status = b.getStatus().name();
        this.generatedAtBs = b.getGeneratedAtBs();
        this.gracePeriodDays = b.getGracePeriodDays();
        this.dueDateBs = b.getDueDateBs();
        this.notes = b.getNotes();
        this.supersedesBillId = b.getSupersedesBillId();
        this.supersededByBillId = b.getSupersededByBillId();
        this.createdAt = b.getCreatedAt();
        this.updatedAt = b.getUpdatedAt();
    }

    public static TenantBillResponse from(TenantBill b) { return new TenantBillResponse(b, null); }

    /** With the month of the bill this one was carried to. */
    public static TenantBillResponse from(TenantBill b, String carriedToMonthBs) {
        return new TenantBillResponse(b, carriedToMonthBs);
    }
}
