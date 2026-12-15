package com.renterp.domain.tenantfinance.service;

import com.renterp.common.exception.InvalidOperationException;
import com.renterp.common.exception.ResourceNotFoundException;
import com.renterp.common.util.BsCalendar;
import com.renterp.domain.tenancy.entity.TenantPropertyMembership;
import com.renterp.domain.tenancy.entity.TenantPropertyMembership.MembershipStatus;
import com.renterp.domain.tenancy.repository.TenantPropertyMembershipRepository;
import com.renterp.domain.tenantfinance.dto.DepositChangeRequest;
import com.renterp.domain.tenantfinance.dto.DepositLedgerResponse;
import com.renterp.domain.tenantfinance.entity.TenantDeposit;
import com.renterp.domain.tenantfinance.entity.TenantDeposit.DepositStatus;
import com.renterp.domain.tenantfinance.entity.TenantDepositEntry;
import com.renterp.domain.tenantfinance.entity.TenantDepositEntry.Kind;
import com.renterp.domain.tenantfinance.repository.TenantDepositEntryRepository;
import com.renterp.domain.tenantfinance.repository.TenantDepositRepository;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.Optional;
import java.util.UUID;

/**
 * The Deposit screen (4 Dec): record the rest of a deposit paid later, correct
 * what was collected, change the agreed deposit, and see the history.
 *
 * <p>{@code tenant_deposits.amount} stays the collected total (move-out
 * settlement reads it); each change also writes a {@link TenantDepositEntry}.
 * Changes stop once the tenancy has ended or the deposit was settled.
 */
@Service
public class DepositLedgerService {

    private static final Logger log = LogManager.getLogger(DepositLedgerService.class);

    private final TenantDepositRepository deposits;
    private final TenantDepositEntryRepository entries;
    private final TenantPropertyMembershipRepository memberships;

    public DepositLedgerService(TenantDepositRepository deposits, TenantDepositEntryRepository entries,
                                TenantPropertyMembershipRepository memberships) {
        this.deposits = deposits;
        this.entries = entries;
        this.memberships = memberships;
    }

    // ── Pure rules (unit tested) ─────────────────────────────────────────

    /** What is still to collect: agreed - collected, never below 0; null when nothing was agreed. */
    static BigDecimal remaining(BigDecimal agreed, BigDecimal collected) {
        if (agreed == null) {
            return null;
        }
        return agreed.subtract(collected == null ? BigDecimal.ZERO : collected).max(BigDecimal.ZERO);
    }

    static boolean editable(MembershipStatus membership, DepositStatus deposit) {
        return membership != MembershipStatus.TERMINATED && (deposit == null || deposit == DepositStatus.HELD);
    }

    // ── Read ────────────────────────────────────────────────────────────

    @Transactional(readOnly = true)
    public DepositLedgerResponse ledger(UUID membershipId) {
        TenantPropertyMembership m = requireMembership(membershipId);
        Optional<TenantDeposit> d = deposits.findByMembershipId(membershipId);
        BigDecimal collected = d.map(TenantDeposit::getAmount).orElse(BigDecimal.ZERO);
        DepositStatus status = d.map(TenantDeposit::getStatus).orElse(null);
        return new DepositLedgerResponse(
                membershipId,
                m.getAgreedDepositAmount(),
                collected,
                remaining(m.getAgreedDepositAmount(), collected),
                status == null ? null : status.name(),
                editable(m.getStatus(), status),
                entries.findByMembershipIdOrderByCreatedAtDesc(membershipId).stream()
                        .map(DepositLedgerResponse.Entry::from).toList());
    }

    // ── Changes ─────────────────────────────────────────────────────────

    /** Money received now: added to what was collected. */
    @Transactional
    public DepositLedgerResponse addPayment(UUID membershipId, DepositChangeRequest req) {
        TenantPropertyMembership m = requireOpen(membershipId);
        BigDecimal amount = req.getAmount();
        if (amount.signum() <= 0) {
            throw new InvalidOperationException("DEPOSIT_AMOUNT_ZERO", "Enter an amount more than 0.");
        }
        String date = day(req.getDateBs());
        TenantDeposit d = heldOrNew(membershipId, date);
        BigDecimal after = d.getAmount().add(amount);
        BigDecimal agreed = m.getAgreedDepositAmount();
        if (agreed != null && after.compareTo(agreed) > 0) {
            throw new InvalidOperationException("DEPOSIT_MORE_THAN_AGREED",
                    "That is more than the agreed deposit. Change the agreed amount first.");
        }
        d.setAmount(after);
        deposits.saveAndFlush(d);
        entries.save(TenantDepositEntry.builder()
                .membershipId(membershipId).kind(Kind.RECEIVED).amount(amount)
                .dateBs(date).note(trim(req.getNote())).build());
        log.info("Deposit received — membership: {}, amount: {}, collected now: {}", membershipId, amount, after);
        return ledger(membershipId);
    }

    /** The collected total was wrong: set it to {@code amount}, with a reason. */
    @Transactional
    public DepositLedgerResponse correct(UUID membershipId, DepositChangeRequest req) {
        requireOpen(membershipId);
        String reason = trim(req.getNote());
        if (reason == null) {
            throw new InvalidOperationException("DEPOSIT_REASON_REQUIRED", "Write why the amount is being corrected.");
        }
        String date = day(req.getDateBs());
        TenantDeposit d = heldOrNew(membershipId, date);
        BigDecimal delta = req.getAmount().subtract(d.getAmount());
        if (delta.signum() == 0) {
            throw new InvalidOperationException("DEPOSIT_NO_CHANGE", "That is already the collected amount.");
        }
        d.setAmount(req.getAmount());
        deposits.saveAndFlush(d);
        entries.save(TenantDepositEntry.builder()
                .membershipId(membershipId).kind(Kind.CORRECTION).amount(delta)
                .dateBs(date).note(reason).build());
        log.info("Deposit corrected — membership: {}, change: {}, collected now: {}", membershipId, delta,
                req.getAmount());
        return ledger(membershipId);
    }

    /** The agreed deposit changed. */
    @Transactional
    public DepositLedgerResponse setAgreed(UUID membershipId, DepositChangeRequest req) {
        TenantPropertyMembership m = requireOpen(membershipId);
        BigDecimal agreed = req.getAmount();
        if (m.getAgreedDepositAmount() != null && m.getAgreedDepositAmount().compareTo(agreed) == 0) {
            throw new InvalidOperationException("DEPOSIT_NO_CHANGE", "That is already the agreed deposit.");
        }
        m.setAgreedDepositAmount(agreed);
        memberships.save(m);
        entries.save(TenantDepositEntry.builder()
                .membershipId(membershipId).kind(Kind.AGREED).amount(agreed)
                .dateBs(day(req.getDateBs())).note(trim(req.getNote())).build());
        log.info("Agreed deposit set — membership: {}, agreed: {}", membershipId, agreed);
        return ledger(membershipId);
    }

    // ── Batch 41 (CR-15): advance credit fills the deposit shortfall ─────

    /** What is still to collect of the deposit, or 0 when nothing is agreed or it can no longer change. */
    @Transactional(readOnly = true)
    public BigDecimal shortfall(UUID membershipId) {
        TenantPropertyMembership m = memberships.findById(membershipId).orElse(null);
        if (m == null || m.getAgreedDepositAmount() == null) {
            return BigDecimal.ZERO;
        }
        Optional<TenantDeposit> d = deposits.findByMembershipId(membershipId);
        if (!editable(m.getStatus(), d.map(TenantDeposit::getStatus).orElse(null))) {
            return BigDecimal.ZERO;
        }
        BigDecimal r = remaining(m.getAgreedDepositAmount(), d.map(TenantDeposit::getAmount).orElse(BigDecimal.ZERO));
        return r == null ? BigDecimal.ZERO : r;
    }

    /**
     * A sent bill's advance credit pays the deposit shortfall: added to what was
     * collected, never above the agreed amount. Returns what fitted.
     */
    @Transactional
    public BigDecimal fillFromCredit(UUID membershipId, BigDecimal amount, String dateBs, String note) {
        if (amount == null || amount.signum() <= 0) {
            return BigDecimal.ZERO;
        }
        BigDecimal fit = amount.min(shortfall(membershipId));
        if (fit.signum() <= 0) {
            return BigDecimal.ZERO;
        }
        TenantDeposit d = heldOrNew(membershipId, dateBs);
        d.setAmount(d.getAmount().add(fit));
        deposits.saveAndFlush(d);
        entries.save(TenantDepositEntry.builder()
                .membershipId(membershipId).kind(Kind.RECEIVED).amount(fit)
                .dateBs(dateBs).note(note).build());
        log.info("Deposit received from advance credit - membership: {}, amount: {}", membershipId, fit);
        return fit;
    }

    /** A cancelled bill gives back the advance credit it put into the deposit. */
    @Transactional
    public void takeBackCredit(UUID membershipId, BigDecimal amount, String dateBs, String note) {
        if (amount == null || amount.signum() <= 0) {
            return;
        }
        deposits.findByMembershipId(membershipId).ifPresent(d -> {
            BigDecimal back = amount.min(d.getAmount());
            if (back.signum() <= 0) {
                return;
            }
            d.setAmount(d.getAmount().subtract(back));
            deposits.saveAndFlush(d);
            entries.save(TenantDepositEntry.builder()
                    .membershipId(membershipId).kind(Kind.CORRECTION).amount(back.negate())
                    .dateBs(dateBs).note(note).build());
            log.info("Deposit from advance credit taken back - membership: {}, amount: {}", membershipId, back);
        });
    }

    // ── Helpers ─────────────────────────────────────────────────────────

    private TenantPropertyMembership requireMembership(UUID id) {
        return memberships.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("TenantPropertyMembership", "id", id));
    }

    private TenantPropertyMembership requireOpen(UUID id) {
        TenantPropertyMembership m = requireMembership(id);
        DepositStatus status = deposits.findByMembershipId(id).map(TenantDeposit::getStatus).orElse(null);
        if (!editable(m.getStatus(), status)) {
            throw new InvalidOperationException("DEPOSIT_CLOSED",
                    "This deposit can no longer be changed: the tenant has moved out or it was settled.");
        }
        return m;
    }

    /** The held deposit, or a new empty one dated {@code date}. */
    private TenantDeposit heldOrNew(UUID membershipId, String date) {
        return deposits.findByMembershipId(membershipId).orElseGet(() -> TenantDeposit.builder()
                .membershipId(membershipId)
                .amount(BigDecimal.ZERO)
                .currency("NPR")
                .status(DepositStatus.HELD)
                .receivedAtBs(date)
                .build());
    }

    private static String day(String dateBs) {
        String today = BsCalendar.today();
        if (dateBs == null || dateBs.isBlank()) {
            return today;
        }
        if (dateBs.compareTo(today) > 0) {
            throw new InvalidOperationException("DATE_IN_FUTURE", "The date cannot be in the future.");
        }
        return dateBs;
    }

    private static String trim(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }
}
