package com.renterp.domain.tenantfinance.service;

import com.renterp.domain.billing.entity.TenantBill;
import com.renterp.domain.billing.repository.TenantBillRepository;
import com.renterp.domain.tenantfinance.entity.AdvanceCredit;
import com.renterp.domain.tenantfinance.repository.AdvanceCreditRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.UUID;

/**
 * Batch 41 (CR-44, CR-15): the advance credit ledger, worked out from the
 * records: approved credit minus what bills that are not cancelled took. A
 * cancelled bill gives its credit back by itself.
 */
@Service
public class AdvanceCreditLedger {

    private final AdvanceCreditRepository credits;
    private final TenantBillRepository bills;

    public AdvanceCreditLedger(AdvanceCreditRepository credits, TenantBillRepository bills) {
        this.credits = credits;
        this.bills = bills;
    }

    @Transactional(readOnly = true)
    public BigDecimal approved(UUID membershipId) {
        return credits.findByMembershipIdAndStatus(membershipId, AdvanceCredit.Status.APPROVED).stream()
                .map(AdvanceCredit::getAmount).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    @Transactional(readOnly = true)
    public BigDecimal used(UUID membershipId) {
        return bills.findByMembershipIdAndStatusNot(membershipId, TenantBill.Status.CANCELLED).stream()
                .map(TenantBill::creditUsed).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    /** True while a tenant's advance record waits for the owner. */
    @Transactional(readOnly = true)
    public boolean pending(UUID membershipId) {
        return credits.existsByMembershipIdAndStatus(membershipId, AdvanceCredit.Status.PENDING);
    }

    /** What the next bill can use, never below 0. */
    @Transactional(readOnly = true)
    public BigDecimal available(UUID membershipId) {
        return approved(membershipId).subtract(used(membershipId)).max(BigDecimal.ZERO)
                .setScale(2, RoundingMode.HALF_UP);
    }

    /**
     * How the credit goes on a bill (CR-15): the deposit shortfall first, then
     * the bill's own charges (never below 0); the rest carries forward.
     */
    public static Use use(BigDecimal credit, BigDecimal shortfall, BigDecimal billOwn) {
        BigDecimal c = credit == null ? BigDecimal.ZERO : credit.max(BigDecimal.ZERO);
        BigDecimal toDeposit = c.min(shortfall == null ? BigDecimal.ZERO : shortfall.max(BigDecimal.ZERO));
        BigDecimal toBill = c.subtract(toDeposit).min(billOwn == null ? BigDecimal.ZERO : billOwn.max(BigDecimal.ZERO));
        return new Use(toDeposit.setScale(2, RoundingMode.HALF_UP), toBill.setScale(2, RoundingMode.HALF_UP),
                c.subtract(toDeposit).subtract(toBill).setScale(2, RoundingMode.HALF_UP));
    }

    /** {@code toDeposit} pays the shortfall line, {@code toBill} the bill, {@code left} carries forward. */
    public record Use(BigDecimal toDeposit, BigDecimal toBill, BigDecimal left) {
        public BigDecimal total() {
            return toDeposit.add(toBill);
        }
    }
}
