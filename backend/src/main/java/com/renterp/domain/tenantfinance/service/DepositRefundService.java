package com.renterp.domain.tenantfinance.service;

import com.renterp.common.exception.ApiException;
import com.renterp.common.util.BsCalendar;
import com.renterp.domain.auth.security.AccessGuard;
import com.renterp.domain.auth.security.AuthUser;
import com.renterp.domain.file.entity.StoredFile;
import com.renterp.domain.file.entity.StoredFile.FilePurpose;
import com.renterp.domain.file.repository.StoredFileRepository;
import com.renterp.domain.file.service.FileService;
import com.renterp.domain.moveout.entity.MoveOut;
import com.renterp.domain.moveout.repository.MoveOutRepository;
import com.renterp.domain.notification.entity.Notification;
import com.renterp.domain.notification.service.NotificationService;
import com.renterp.domain.tenancy.entity.TenantPropertyMembership;
import com.renterp.domain.tenancy.repository.TenantProfileRepository;
import com.renterp.domain.tenancy.repository.TenantPropertyMembershipRepository;
import com.renterp.domain.moveout.service.MoveOutRules;
import com.renterp.domain.tenantfinance.dto.DepositRefundDecisionRequest;
import com.renterp.domain.tenantfinance.dto.DepositRefundRequest;
import com.renterp.domain.tenantfinance.dto.DepositRefundResponse;
import com.renterp.domain.tenantfinance.entity.DepositRefund;
import com.renterp.domain.tenantfinance.entity.DepositRefund.Status;
import com.renterp.domain.tenantfinance.entity.TenantDeposit;
import com.renterp.domain.tenantfinance.entity.TenantDepositEntry;
import com.renterp.domain.tenantfinance.repository.DepositRefundRepository;
import com.renterp.domain.tenantfinance.repository.TenantDepositEntryRepository;
import com.renterp.domain.tenantfinance.repository.TenantDepositRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Batch 38: deposit refunds (flow map "Deposit refund", CR-15, CR-24, CR-28).
 *
 * <ul>
 *   <li>CR-15: the deposit never pays bills. The settlement bill is paid like
 *       any bill; the deposit comes back through a refund.</li>
 *   <li>CR-24: only after the settlement bill is issued; the owner starts it with
 *       an amount (never more than is left), a method and an optional proof.
 *       One pending at a time; a pending refund cannot be withdrawn.</li>
 *   <li>CR-28: the tenant approves or rejects it; reminders after 1, 3 and 7
 *       days, then weekly. Approved: posted to the deposit history, never
 *       changes; the owner may refund the rest later. Rejected: nothing changes,
 *       the owner is told and may try a corrected amount.</li>
 * </ul>
 * What is left to refund is the deposit held, plus unused advance left after
 * the settlement bill, plus any rent credit larger than the settlement bill.
 * An approved refund takes the advance first, then that credit, then the deposit.
 */
@Slf4j
@Service
public class DepositRefundService {

    private final DepositRefundRepository refunds;
    private final TenantDepositRepository deposits;
    private final TenantDepositEntryRepository entries;
    private final AdvanceLedgerService advanceLedger;
    private final MoveOutRepository moveOuts;
    private final TenantPropertyMembershipRepository memberships;
    private final TenantProfileRepository profiles;
    private final StoredFileRepository files;
    private final FileService fileService;
    private final AccessGuard guard;
    private final NotificationService notifier;

    public DepositRefundService(DepositRefundRepository refunds, TenantDepositRepository deposits,
                                TenantDepositEntryRepository entries, AdvanceLedgerService advanceLedger,
                                MoveOutRepository moveOuts, TenantPropertyMembershipRepository memberships,
                                TenantProfileRepository profiles, StoredFileRepository files,
                                FileService fileService, AccessGuard guard, NotificationService notifier) {
        this.refunds = refunds;
        this.deposits = deposits;
        this.entries = entries;
        this.advanceLedger = advanceLedger;
        this.moveOuts = moveOuts;
        this.memberships = memberships;
        this.profiles = profiles;
        this.files = files;
        this.fileService = fileService;
        this.guard = guard;
        this.notifier = notifier;
    }

    // ── Amounts ──────────────────────────────────────────────────────────────

    /** What is left of each part, and in total. */
    public record Left(BigDecimal deposit, BigDecimal advance, BigDecimal credit, BigDecimal refunded) {
        public BigDecimal total() {
            return deposit.add(advance).add(credit);
        }
    }

    @Transactional(readOnly = true)
    public Left left(UUID membershipId) {
        List<DepositRefund> approved = refunds.findByMembershipIdAndStatus(membershipId, Status.APPROVED);
        BigDecimal depositRefunded = sum(approved.stream().map(DepositRefund::getDepositPart).toList());
        BigDecimal refunded = sum(approved.stream().map(DepositRefund::getAmount).toList());
        BigDecimal creditRefunded = refunded.subtract(depositRefunded)
                .subtract(sum(approved.stream().map(DepositRefund::getAdvancePart).toList()));
        BigDecimal collected = deposits.findByMembershipId(membershipId)
                .filter(d -> d.getStatus() != TenantDeposit.DepositStatus.FORFEITED
                        && d.getStatus() != TenantDeposit.DepositStatus.APPLIED_TO_BALANCE)
                .map(TenantDeposit::getAmount).orElse(BigDecimal.ZERO);
        BigDecimal deposit = collected.subtract(depositRefunded).max(BigDecimal.ZERO);
        BigDecimal credit = settledMoveOut(membershipId).map(MoveOut::getRefundableCredit).orElse(BigDecimal.ZERO);
        credit = (credit == null ? BigDecimal.ZERO : credit).subtract(creditRefunded).max(BigDecimal.ZERO);
        BigDecimal advance = advanceLedger.available(membershipId).max(BigDecimal.ZERO);
        return new Left(deposit, advance, credit, refunded);
    }

    /** Split an approved amount: advance first, then rent credit, then the deposit. */
    static BigDecimal[] split(BigDecimal amount, Left left) {
        BigDecimal advance = amount.min(left.advance());
        BigDecimal rest = amount.subtract(advance);
        BigDecimal credit = rest.min(left.credit());
        BigDecimal deposit = rest.subtract(credit);
        return new BigDecimal[]{advance, credit, deposit};
    }

    // ── Read ─────────────────────────────────────────────────────────────────

    @Transactional(readOnly = true)
    public DepositRefundResponse forMembership(UUID membershipId) {
        Left left = left(membershipId);
        String blocked = blockedReason(membershipId, left);
        return new DepositRefundResponse(membershipId, left.deposit(), left.advance(), left.credit(), left.total(),
                left.refunded(), blocked == null, blocked,
                refunds.findByMembershipIdOrderByCreatedAtDesc(membershipId).stream()
                        .map(DepositRefundResponse.Item::from).toList());
    }

    /** CR-24: why the owner cannot start a refund now, or null. */
    private String blockedReason(UUID membershipId, Left left) {
        if (settledMoveOut(membershipId).isEmpty()) {
            return "A deposit refund starts after the settlement bill is issued.";
        }
        if (refunds.existsByMembershipIdAndStatus(membershipId, Status.PENDING)) {
            return "A refund is waiting for the tenant. Wait for their answer first.";
        }
        if (left.total().signum() <= 0) {
            return "Nothing is left to refund.";
        }
        return null;
    }

    // ── Owner starts a refund ────────────────────────────────────────────────

    @Transactional
    public DepositRefundResponse start(UUID membershipId, DepositRefundRequest req) {
        AuthUser user = guard.requireUser();
        TenantPropertyMembership m = memberships.findById(membershipId)
                .orElseThrow(() -> ApiException.notFound("MEMBERSHIP_NOT_FOUND", "Tenancy not found."));
        MoveOut mo = settledMoveOut(membershipId).orElseThrow(() -> ApiException.conflict("SETTLEMENT_NOT_ISSUED",
                "A deposit refund starts after the settlement bill is issued."));
        if (refunds.existsByMembershipIdAndStatus(membershipId, Status.PENDING)) {
            throw ApiException.conflict("REFUND_PENDING", "A refund is waiting for the tenant. Wait for their answer.");
        }
        Left left = left(membershipId);
        if (left.total().signum() <= 0) {
            throw ApiException.conflict("NOTHING_TO_REFUND", "Nothing is left to refund.");
        }
        if (req.getAmount().compareTo(left.total()) > 0) {
            throw ApiException.badRequest("REFUND_TOO_HIGH",
                    "That is more than is left to refund (" + NotificationService.rs(left.total()) + ").");
        }
        UUID proof = null;
        if (req.getProofFileId() != null) {
            StoredFile f = files.findByIdAndDeletedAtIsNull(req.getProofFileId())
                    .filter(x -> x.getOwnerUserId().equals(user.userId()) && x.getPurpose() == FilePurpose.PAYMENT_PROOF)
                    .orElseThrow(() -> ApiException.badRequest("PROOF_INVALID",
                            "The proof must be a payment proof you uploaded."));
            fileService.attachToProperty(f, m.getPropertyId());
            proof = f.getId();
        }
        DepositRefund r = refunds.saveAndFlush(DepositRefund.builder()
                .membershipId(membershipId)
                .propertyId(m.getPropertyId())
                .moveOutId(mo.getId())
                .amount(req.getAmount())
                .method(req.getMethod())
                .proofFileId(proof)
                .note(req.getNote() == null || req.getNote().isBlank() ? null : req.getNote().trim())
                .requestedBy(user.userId())
                .build());
        log.info("Deposit refund started - membership: {}, amount: {}", membershipId, req.getAmount());
        notifier.toTenant(membershipId, Notification.Type.DEPOSIT_REFUND_REQUESTED,
                NotificationService.rs(req.getAmount()) + " · approve or reject", "DEPOSIT_REFUND", r.getId());
        return forMembership(membershipId);
    }

    // ── Tenant decides ──────────────────────────────────────────────────────

    @Transactional
    public DepositRefundResponse approve(UUID refundId) {
        DepositRefund r = lockPending(refundId);
        Left left = left(r.getMembershipId());
        if (r.getAmount().compareTo(left.total()) > 0) {
            // Something changed since it was started (e.g. a correction): the owner must start it again.
            throw ApiException.conflict("REFUND_TOO_HIGH",
                    "This refund is more than is left now. Ask your owner to send it again.");
        }
        BigDecimal[] parts = split(r.getAmount(), left);
        r.setAdvancePart(parts[0]);
        r.setDepositPart(parts[2]);
        r.setStatus(Status.APPROVED);
        r.setDecidedAt(Instant.now());
        refunds.save(r);
        if (parts[2].signum() > 0) {
            entries.save(TenantDepositEntry.builder()
                    .membershipId(r.getMembershipId())
                    .kind(TenantDepositEntry.Kind.REFUNDED)
                    .amount(parts[2])
                    .dateBs(BsCalendar.today())
                    .note("Refunded (" + r.getMethod().name().toLowerCase() + ")")
                    .build());
            deposits.findByMembershipId(r.getMembershipId()).ifPresent(d -> {
                boolean all = left.deposit().subtract(parts[2]).signum() <= 0;
                d.setStatus(all ? TenantDeposit.DepositStatus.REFUNDED_FULL
                        : TenantDeposit.DepositStatus.REFUNDED_PARTIAL);
                deposits.save(d);
            });
        }
        log.info("Deposit refund approved - refund: {}, advance: {}, credit: {}, deposit: {}", r.getId(),
                parts[0], parts[1], parts[2]);
        notifier.toPropertyStaff(r.getPropertyId(), Notification.Type.DEPOSIT_REFUND_APPROVED,
                tenantName(r) + " · " + NotificationService.rs(r.getAmount()), "DEPOSIT_REFUND", r.getId());
        return forMembership(r.getMembershipId());
    }

    @Transactional
    public DepositRefundResponse reject(UUID refundId, DepositRefundDecisionRequest req) {
        DepositRefund r = lockPending(refundId);
        r.setStatus(Status.REJECTED);
        r.setDecidedAt(Instant.now());
        r.setRejectReason(req == null || req.getReason() == null || req.getReason().isBlank() ? null
                : req.getReason().trim());
        refunds.save(r);
        log.info("Deposit refund rejected - refund: {}", r.getId());
        notifier.toPropertyStaff(r.getPropertyId(), Notification.Type.DEPOSIT_REFUND_REJECTED,
                tenantName(r) + " · " + NotificationService.rs(r.getAmount())
                        + (r.getRejectReason() == null ? "" : " · " + r.getRejectReason()),
                "DEPOSIT_REFUND", r.getId());
        return forMembership(r.getMembershipId());
    }

    // ── Reminders (CR-28: 1, 3, 7 days, then weekly) ──────────────────────

    @Scheduled(cron = "${app.deposit-refunds.reminder-cron:0 50 9 * * *}", zone = "Asia/Kathmandu")
    @Transactional
    public void reminderJob() {
        int sent = remind(Instant.now());
        if (sent > 0) {
            log.info("Deposit refund reminders sent: {}", sent);
        }
    }

    @Transactional
    public int remind(Instant now) {
        int sent = 0;
        for (DepositRefund r : refunds.findByStatus(Status.PENDING)) {
            long days = Duration.between(r.getRequestedAt(), now).toDays();
            if (!MoveOutRules.reminderDue(r.getRemindersSent(), days)) {
                continue;
            }
            r.setRemindersSent(r.getRemindersSent() + 1);
            r.setLastReminderAt(now);
            refunds.save(r);
            notifier.toTenant(r.getMembershipId(), Notification.Type.DEPOSIT_REFUND_REQUESTED,
                    "Reminder · " + NotificationService.rs(r.getAmount()) + " · approve or reject",
                    "DEPOSIT_REFUND", r.getId());
            sent++;
        }
        return sent;
    }

    // ── Helpers ──────────────────────────────────────────────────────────────

    /** The tenancy's move-out whose settlement bill is issued (the latest). */
    private Optional<MoveOut> settledMoveOut(UUID membershipId) {
        return moveOuts.findByMembershipIdAndStatus(membershipId, MoveOut.Status.SETTLED).stream()
                .filter(mo -> mo.getSettlementBillId() != null)
                .reduce((a, b) -> b);
    }

    private DepositRefund lockPending(UUID refundId) {
        DepositRefund r = refunds.findByIdForUpdate(refundId)
                .orElseThrow(() -> ApiException.notFound("REFUND_NOT_FOUND", "Refund not found."));
        if (r.getStatus() != Status.PENDING) {
            throw ApiException.conflict("REFUND_DECIDED", "This refund was already " + r.getStatus().name()
                    .toLowerCase() + ".");
        }
        return r;
    }

    private String tenantName(DepositRefund r) {
        return memberships.findById(r.getMembershipId())
                .flatMap(m -> profiles.findById(m.getTenantProfileId()))
                .map(p -> p.getFullName()).orElse("");
    }

    private static BigDecimal sum(List<BigDecimal> values) {
        return values.stream().filter(java.util.Objects::nonNull).reduce(BigDecimal.ZERO, BigDecimal::add);
    }
}
