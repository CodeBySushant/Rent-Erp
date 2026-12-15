package com.renterp.domain.tenantfinance.service;

import com.renterp.domain.billing.entity.TenantBill;
import com.renterp.domain.billing.repository.TenantBillRepository;
import com.renterp.domain.moveout.entity.MoveOut;
import com.renterp.domain.moveout.repository.MoveOutRepository;
import com.renterp.domain.tenantfinance.dto.AdvanceLedgerResponse;
import com.renterp.domain.tenantfinance.dto.AdvanceLedgerResponse.Entry;
import com.renterp.domain.tenantfinance.entity.TenantAdvanceRent;
import com.renterp.domain.tenantfinance.repository.TenantAdvanceRentRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

/**
 * The advance ledger, worked out from the records themselves: advance received
 * (tenant_advance_rent), advance used (advance_applied_amount on bills that are
 * not cancelled) and advance refunded (settled move-outs). A cancelled bill gives
 * its advance back automatically, so nothing is ever used twice.
 */
@Service
public class AdvanceLedgerService {

    private final TenantAdvanceRentRepository advances;
    private final TenantBillRepository bills;
    private final MoveOutRepository moveOuts;

    public AdvanceLedgerService(TenantAdvanceRentRepository advances, TenantBillRepository bills,
                                MoveOutRepository moveOuts) {
        this.advances = advances;
        this.bills = bills;
        this.moveOuts = moveOuts;
    }

    /** Batch 38: approved deposit refunds that gave back unused advance (set by Spring). */
    private com.renterp.domain.tenantfinance.repository.DepositRefundRepository refunds;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setRefunds(com.renterp.domain.tenantfinance.repository.DepositRefundRepository refunds) {
        this.refunds = refunds;
    }

    @Transactional(readOnly = true)
    public BigDecimal available(UUID membershipId) {
        return AdvanceRules.available(received(membershipId), applied(membershipId), refunded(membershipId));
    }

    /** True when a bill that is not cancelled is already this tenancy's final bill. */
    @Transactional(readOnly = true)
    public boolean hasFinalBill(UUID membershipId) {
        return liveBills(membershipId).stream().anyMatch(TenantBill::isFinalBill);
    }

    /**
     * At settlement: mark the tenancy's advance records closed - REFUNDED when
     * some is given back, CONSUMED when all was used. The amounts themselves
     * stay in the ledger (bills and the move-out record).
     */
    @Transactional
    public void closeAtSettlement(UUID membershipId, BigDecimal refunded) {
        TenantAdvanceRent.AdvanceStatus s = refunded != null && refunded.signum() > 0
                ? TenantAdvanceRent.AdvanceStatus.REFUNDED : TenantAdvanceRent.AdvanceStatus.CONSUMED;
        for (TenantAdvanceRent a : activeAdvances(membershipId)) {
            if (a.getStatus() == TenantAdvanceRent.AdvanceStatus.HELD) {
                a.setStatus(s);
                advances.save(a);
            }
        }
    }

    @Transactional(readOnly = true)
    public AdvanceLedgerResponse ledger(UUID membershipId) {
        List<Entry> entries = new ArrayList<>();
        for (TenantAdvanceRent a : activeAdvances(membershipId)) {
            entries.add(new Entry("RECEIVED", a.getCoveredFromBs(), a.getAmount(), null, null, false, a.getNotes()));
        }
        for (TenantBill b : liveBills(membershipId)) {
            if (b.getAdvanceAppliedAmount() != null && b.getAdvanceAppliedAmount().signum() > 0) {
                entries.add(new Entry("APPLIED", b.getGeneratedAtBs(), b.getAdvanceAppliedAmount(), b.getId(),
                        b.getBillingMonthBs(), b.isFinalBill(),
                        b.isFinalBill() ? "Last month's rent" : "Used on a monthly bill"));
            }
        }
        for (com.renterp.domain.tenantfinance.entity.DepositRefund r : approvedRefunds(membershipId)) {
            if (r.getAdvancePart() != null && r.getAdvancePart().signum() > 0) {
                entries.add(new Entry("REFUNDED", null, r.getAdvancePart(), null, null, false,
                        "Refunded after move-out"));
            }
        }
        for (MoveOut mo : settled(membershipId)) {
            if (mo.getAdvanceRefund() != null && mo.getAdvanceRefund().signum() > 0) {
                entries.add(new Entry("REFUNDED", mo.getMovedOutBs(), mo.getAdvanceRefund(), null, null, false,
                        "Refunded at move-out"));
            }
        }
        entries.sort(Comparator.comparing((Entry e) -> e.dateBs() == null ? "" : e.dateBs()));
        BigDecimal received = received(membershipId);
        BigDecimal applied = applied(membershipId);
        BigDecimal refunded = refunded(membershipId);
        return new AdvanceLedgerResponse(received, applied, refunded,
                AdvanceRules.available(received, applied, refunded), entries);
    }

    private BigDecimal received(UUID membershipId) {
        return activeAdvances(membershipId).stream().map(TenantAdvanceRent::getAmount)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private BigDecimal applied(UUID membershipId) {
        return liveBills(membershipId).stream().map(TenantBill::getAdvanceAppliedAmount)
                .filter(java.util.Objects::nonNull).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private BigDecimal refunded(UUID membershipId) {
        BigDecimal legacy = settled(membershipId).stream().map(MoveOut::getAdvanceRefund)
                .filter(java.util.Objects::nonNull).reduce(BigDecimal.ZERO, BigDecimal::add);
        return legacy.add(approvedRefunds(membershipId).stream()
                .map(com.renterp.domain.tenantfinance.entity.DepositRefund::getAdvancePart)
                .filter(java.util.Objects::nonNull).reduce(BigDecimal.ZERO, BigDecimal::add));
    }

    private List<com.renterp.domain.tenantfinance.entity.DepositRefund> approvedRefunds(UUID membershipId) {
        return refunds == null ? List.of() : refunds.findByMembershipIdAndStatus(membershipId,
                com.renterp.domain.tenantfinance.entity.DepositRefund.Status.APPROVED);
    }

    private List<TenantAdvanceRent> activeAdvances(UUID membershipId) {
        return advances.findByMembershipIdOrderByCoveredFromBsAsc(membershipId).stream()
                .filter(TenantAdvanceRent::isActive).toList();
    }

    private List<TenantBill> liveBills(UUID membershipId) {
        return bills.findByMembershipIdAndStatusNot(membershipId, TenantBill.Status.CANCELLED);
    }

    private List<MoveOut> settled(UUID membershipId) {
        return moveOuts.findByMembershipIdAndStatus(membershipId, MoveOut.Status.SETTLED);
    }
}
