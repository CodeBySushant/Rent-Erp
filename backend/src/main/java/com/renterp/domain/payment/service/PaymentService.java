package com.renterp.domain.payment.service;

import com.renterp.domain.notification.entity.Notification;
import com.renterp.domain.notification.service.NotificationService;
import com.renterp.common.exception.ApiException;
import com.renterp.common.util.BsCalendar;
import com.renterp.domain.auth.security.AccessGuard;
import com.renterp.domain.auth.security.AuthUser;
import com.renterp.domain.billing.entity.TenantBill;
import com.renterp.domain.billing.repository.TenantBillRepository;
import com.renterp.domain.billing.service.CarryForwardService;
import com.renterp.domain.file.entity.StoredFile;
import com.renterp.domain.file.entity.StoredFile.FilePurpose;
import com.renterp.domain.file.repository.StoredFileRepository;
import com.renterp.domain.payment.dto.PaymentResponse;
import com.renterp.domain.payment.dto.PaymentResponse.BillState;
import com.renterp.domain.payment.dto.RecordPaymentRequest;
import com.renterp.domain.payment.entity.Payment;
import com.renterp.domain.payment.entity.Payment.Source;
import com.renterp.domain.payment.entity.Payment.Status;
import com.renterp.domain.payment.repository.PaymentRepository;
import com.renterp.domain.tenancy.repository.TenantProfileRepository;
import com.renterp.domain.tenancy.repository.TenantPropertyMembershipRepository;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Payments against tenant bills.
 *
 * <ul>
 *   <li><b>Owner records</b> money received → APPROVED and applied at once.</li>
 *   <li><b>Tenant sends proof</b> → PENDING; the bill does not change.</li>
 *   <li><b>Owner approves</b> → applied; <b>rejects</b> (with a reason) → REJECTED;
 *       the <b>tenant withdraws</b> while pending → CANCELLED.</li>
 * </ul>
 *
 * A payment changes a bill exactly once: applying happens only on the move to
 * APPROVED, in one transaction holding row locks on the payment and the bill,
 * and the database requires {@code applied_at} to be set exactly when the
 * status is APPROVED. A payment can never exceed what is still owed. A repeated
 * submit with the same Idempotency-Key returns the first payment.
 *
 * Batch 32: a bill whose balance was carried forward takes no new payments
 * (they go to the bill that holds the money now); a receipt sent before the
 * carry is applied to that bill when approved ({@code appliedBillId}).
 *
 * Authorization (who may act on which bill) is checked by the controller.
 */
@Service
public class PaymentService {

    private static final Logger log = LogManager.getLogger(PaymentService.class);

    private final NotificationService notifier;
    private final PaymentRepository payments;
    private final TenantBillRepository bills;
    private final StoredFileRepository files;
    private final TenantProfileRepository profiles;
    private final TenantPropertyMembershipRepository memberships;
    private final AccessGuard guard;
    private final com.renterp.domain.file.service.FileService fileService;
    private final CarryForwardService carryForward;

    public PaymentService(PaymentRepository payments, TenantBillRepository bills, StoredFileRepository files,
                          TenantProfileRepository profiles, TenantPropertyMembershipRepository memberships,
                          AccessGuard guard, NotificationService notifier,
                          com.renterp.domain.file.service.FileService fileService,
                          CarryForwardService carryForward) {
        this.carryForward = carryForward;
        this.fileService = fileService;
        this.payments = payments;
        this.bills = bills;
        this.files = files;
        this.profiles = profiles;
        this.memberships = memberships;
        this.guard = guard;
        this.notifier = notifier;
    }

    /** Batch 40 (M05): the bill runs (set by Spring; null in plain unit tests). */
    private com.renterp.domain.billing.repository.BillingRunRepository runs;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setRuns(com.renterp.domain.billing.repository.BillingRunRepository runs) {
        this.runs = runs;
    }

    /**
     * Batch 40 (M05): while a later month's bill run waits as a draft, the
     * bill's balance is already part of that draft (carried forward). Money
     * applied now would leave the draft wrong, so it waits until the run is
     * sent or cancelled. A tenant can still send a receipt meanwhile.
     */
    void requireNoDraftAfter(TenantBill bill) {
        if (runs == null) {
            return;
        }
        runs.findByPropertyIdAndStatus(bill.getPropertyId(), com.renterp.domain.billing.entity.BillingRun.Status.DRAFT)
                .stream()
                .filter(r -> r.getBillingMonthBs() != null
                        && r.getBillingMonthBs().compareTo(bill.getBillingMonthBs()) > 0)
                .findFirst()
                .ifPresent(r -> {
                    throw ApiException.conflict("RUN_IN_DRAFT", "A bill run for " + r.getBillingMonthBs()
                            + " is waiting to be sent. Send or cancel it first, then record this payment.");
                });
    }

    /** Owner: money received in cash, bank, wallet… → approved and applied now. */
    @Transactional
    public PaymentResponse record(UUID billId, RecordPaymentRequest req, String idempotencyKey) {
        AuthUser user = guard.requireUser();
        Optional<Payment> replay = replay(user, idempotencyKey, billId);
        if (replay.isPresent()) {
            return response(replay.get());
        }
        validateDate(req.getPaidAtBs());
        TenantBill bill = lockPayableBill(billId);
        requireNotCarried(bill);
        requireNoDraftAfter(bill);
        requireWithinBalance(bill, req.getAmount());

        Payment p = payments.save(Payment.builder()
                .propertyId(bill.getPropertyId())
                .membershipId(bill.getMembershipId())
                .billId(bill.getId())
                .amount(req.getAmount())
                .method(req.getMethod())
                .source(Source.OWNER_RECORDED)
                .status(Status.APPROVED)
                .paidAtBs(req.getPaidAtBs())
                .reference(req.getReference())
                .note(req.getNote())
                .submittedBy(user.userId())
                .decidedBy(user.userId())
                .decidedAt(Instant.now())
                .appliedAt(Instant.now())
                .idempotencyKey(blankToNull(idempotencyKey))
                .build());
        apply(bill, p.getAmount());
        log.info("Payment recorded — bill: {}, amount: {}, method: {}", billId, p.getAmount(), p.getMethod());
        notifier.toTenant(bill.getMembershipId(), Notification.Type.PAYMENT_RECORDED,
                NotificationService.rs(p.getAmount()) + " · " + bill.getBillingMonthBs(), "BILL", bill.getId());
        return PaymentResponse.from(p, state(bill));
    }

    /**
     * Move-out: part of the held deposit pays an unpaid bill. Recorded as an
     * approved owner payment (method OTHER) so the bill's history shows it,
     * and applied exactly like any other approved payment.
     */
    @Transactional
    public void applyFromDeposit(UUID billId, BigDecimal amount, String paidAtBs, UUID ownerUserId) {
        TenantBill bill = lockPayableBill(billId);
        requireWithinBalance(bill, amount);
        Payment p = payments.save(Payment.builder()
                .propertyId(bill.getPropertyId())
                .membershipId(bill.getMembershipId())
                .billId(bill.getId())
                .amount(amount)
                .method(Payment.Method.OTHER)
                .source(Source.OWNER_RECORDED)
                .status(Status.APPROVED)
                .paidAtBs(paidAtBs)
                .note("Deposit applied at move-out")
                .submittedBy(ownerUserId)
                .decidedBy(ownerUserId)
                .decidedAt(Instant.now())
                .appliedAt(Instant.now())
                .build());
        apply(bill, p.getAmount());
    }

    /** Tenant: a receipt for money they paid → pending until the owner decides. */
    @Transactional
    public PaymentResponse submitProof(UUID billId, RecordPaymentRequest req, String idempotencyKey) {
        AuthUser user = guard.requireUser();
        Optional<Payment> replay = replay(user, idempotencyKey, billId);
        if (replay.isPresent()) {
            return response(replay.get());
        }
        validateDate(req.getPaidAtBs());
        if (req.getProofFileId() == null) {
            throw ApiException.badRequest("PROOF_REQUIRED", "Attach a photo or PDF of the payment receipt.");
        }
        StoredFile proof = files.findByIdAndDeletedAtIsNull(req.getProofFileId())
                .filter(f -> f.getOwnerUserId().equals(user.userId()))
                .orElseThrow(() -> ApiException.badRequest("PROOF_INVALID",
                        "The receipt must be a file you uploaded."));
        if (proof.getPurpose() != FilePurpose.PAYMENT_PROOF) {
            throw ApiException.badRequest("PROOF_INVALID", "Upload the receipt as a payment proof.");
        }
        TenantBill bill = lockPayableBill(billId);
        requireNotCarried(bill);
        // H5: the receipt belongs to this bill's property, so the owner can open it.
        proof = fileService.attachToProperty(proof, bill.getPropertyId());
        requireWithinBalance(bill, req.getAmount());
        // Batch 32: also a receipt still waiting on an older bill carried onto this one.
        if (payments.existsWaitingFor(billId, Status.PENDING)) {
            throw ApiException.conflict("PAYMENT_PENDING",
                    "A payment for this bill is already waiting for the owner.");
        }
        // Batch 31: sent again after a rejection - the new receipt replaces the
        // newest rejected one that has not been replaced yet (V39).
        UUID replaces = payments.findFirstByBillIdAndSourceAndStatusOrderByCreatedAtDesc(
                        billId, Source.TENANT_PROOF, Status.REJECTED)
                .filter(r -> payments.findFirstByReplacesPaymentId(r.getId()).isEmpty())
                .map(Payment::getId).orElse(null);
        Payment p = payments.save(Payment.builder()
                .propertyId(bill.getPropertyId())
                .membershipId(bill.getMembershipId())
                .billId(bill.getId())
                .amount(req.getAmount())
                .method(req.getMethod())
                .source(Source.TENANT_PROOF)
                .status(Status.PENDING)
                .paidAtBs(req.getPaidAtBs())
                .reference(req.getReference())
                .note(req.getNote())
                .proofFileId(proof.getId())
                .replacesPaymentId(replaces)
                .submittedBy(user.userId())
                .idempotencyKey(blankToNull(idempotencyKey))
                .build());
        log.info("Payment proof submitted — bill: {}, amount: {}, replaces: {}", billId, p.getAmount(), replaces);
        notifier.toPropertyStaff(bill.getPropertyId(), Notification.Type.PAYMENT_PROOF_WAITING,
                NotificationService.rs(p.getAmount()) + " · " + bill.getBillingMonthBs() + tenantName(bill.getMembershipId())
                        + (replaces == null ? "" : " · sent again"),
                "BILL", bill.getId());
        return PaymentResponse.from(p, state(bill), extra(p, bill));
    }

    /** Owner accepts a tenant's proof: the bill is reduced, once. */
    @Transactional
    public PaymentResponse approve(UUID paymentId) {
        AuthUser user = guard.requireUser();
        Payment p = lockPending(paymentId);
        TenantBill sentFor = lockPayableBill(p.getBillId());
        // Batch 32: the receipt's bill may have been carried forward since it was
        // sent; the money goes to the bill that holds the balance now.
        TenantBill bill = carryForward.holderForUpdate(sentFor);
        if (bill != sentFor) {
            requirePayable(bill);
            p.setAppliedBillId(bill.getId());
        }
        requireNoDraftAfter(bill);
        if (p.getAmount().compareTo(bill.getBalanceDue()) > 0) {
            throw ApiException.conflict("EXCEEDS_BALANCE", "This payment is more than the bill still owes ("
                    + bill.getBalanceDue().toPlainString() + "). Reject it and ask the tenant to resend.");
        }
        p.setStatus(Status.APPROVED);
        p.setDecidedBy(user.userId());
        p.setDecidedAt(Instant.now());
        p.setAppliedAt(Instant.now());
        payments.save(p);
        apply(bill, p.getAmount());
        log.info("Payment approved — payment: {}, bill: {}, sent for: {}", paymentId, bill.getId(), sentFor.getId());
        notifier.toTenant(bill.getMembershipId(), Notification.Type.PAYMENT_APPROVED,
                NotificationService.rs(p.getAmount()) + " · " + bill.getBillingMonthBs(), "BILL", bill.getId());
        return PaymentResponse.from(p, state(bill), extra(p, bill));
    }

    @Transactional
    public PaymentResponse reject(UUID paymentId, String reason) {
        AuthUser user = guard.requireUser();
        Payment p = lockPending(paymentId);
        p.setStatus(Status.REJECTED);
        p.setDecidedBy(user.userId());
        p.setDecidedAt(Instant.now());
        p.setRejectionReason(reason.trim());
        payments.save(p);
        log.info("Payment rejected — payment: {}", paymentId);
        notifier.toTenant(p.getMembershipId(), Notification.Type.PAYMENT_REJECTED,
                NotificationService.rs(p.getAmount()) + " · " + p.getRejectionReason(), "BILL", p.getBillId());
        return response(p);
    }

    /** Tenant withdraws their own proof while it is still pending. */
    @Transactional
    public PaymentResponse cancel(UUID paymentId) {
        Payment p = lockPending(paymentId);
        p.setStatus(Status.CANCELLED);
        payments.save(p);
        return response(p);
    }

    @Transactional(readOnly = true)
    public List<PaymentResponse> forBill(UUID billId) {
        TenantBill bill = bills.findById(billId).orElse(null);
        return payments.findForBill(billId).stream()
                .map(p -> PaymentResponse.from(p, null, extra(p, bill))).toList();
    }

    @Transactional(readOnly = true)
    public Page<PaymentResponse> forProperty(UUID propertyId, Status status, Pageable pageable) {
        Page<Payment> page = status == null ? payments.findByPropertyId(propertyId, pageable)
                : payments.findByPropertyIdAndStatus(propertyId, status, pageable);
        return page.map(p -> PaymentResponse.from(p, null, extra(p, null)));
    }

    /** The signed-in tenant's own payments, newest first. */
    @Transactional(readOnly = true)
    public Page<PaymentResponse> mine(Pageable pageable) {
        AuthUser user = guard.requireUser();
        List<UUID> ids = profiles.findByUserId(user.userId())
                .map(tp -> memberships.findByTenantProfileId(tp.getId(), Pageable.unpaged()).getContent()
                        .stream().map(m -> m.getId()).toList())
                .orElse(List.of());
        if (ids.isEmpty()) {
            return Page.empty(pageable);
        }
        return payments.findByMembershipIdIn(ids, pageable).map(p -> PaymentResponse.from(p, null, extra(p, null)));
    }

    // ── Rules ───────────────────────────────────────────────────────────────

    /**
     * Idempotent replay (L3): the same key from the same user returns the first
     * payment - but only for the same bill. Reusing a key for another bill is a
     * client bug and is refused instead of silently returning the wrong payment.
     */
    private Optional<Payment> replay(AuthUser user, String key, UUID billId) {
        String k = blankToNull(key);
        if (k == null) {
            return Optional.empty();
        }
        Optional<Payment> earlier = payments.findBySubmittedByAndIdempotencyKey(user.userId(), k);
        if (earlier.isPresent() && !earlier.get().getBillId().equals(billId)) {
            throw ApiException.conflict("IDEMPOTENCY_KEY_REUSED",
                    "This Idempotency-Key was already used for a different bill.");
        }
        return earlier;
    }

    private TenantBill lockPayableBill(UUID billId) {
        TenantBill bill = bills.findByIdForUpdate(billId)
                .orElseThrow(() -> ApiException.notFound("BILL_NOT_FOUND", "Bill not found."));
        requirePayable(bill);
        return bill;
    }

    private static void requirePayable(TenantBill bill) {
        if (bill.getStatus() != TenantBill.Status.ISSUED || bill.getSupersededByBillId() != null) {
            throw ApiException.badRequest("BILL_NOT_PAYABLE", bill.getStatus() == TenantBill.Status.DRAFT
                    ? "This bill has not been sent yet." : "This bill is no longer active.");
        }
    }

    /** Batch 32: money for a carried bill is paid on the bill that holds it now. */
    private void requireNotCarried(TenantBill bill) {
        if (bill.getCarriedToBillId() != null) {
            String month = bills.findById(bill.getCarriedToBillId()).map(TenantBill::getBillingMonthBs).orElse("the newer");
            throw ApiException.conflict("BILL_CARRIED_FORWARD", "This bill's unpaid balance was moved to the "
                    + month + " bill. Pay that bill instead.");
        }
    }

    private Payment lockPending(UUID paymentId) {
        Payment p = payments.findByIdForUpdate(paymentId)
                .orElseThrow(() -> ApiException.notFound("PAYMENT_NOT_FOUND", "Payment not found."));
        if (p.getStatus() != Status.PENDING) {
            throw ApiException.conflict("PAYMENT_ALREADY_DECIDED",
                    "This payment is already " + p.getStatus().name().toLowerCase() + ".");
        }
        return p;
    }

    private static void requireWithinBalance(TenantBill bill, BigDecimal amount) {
        if (bill.getBalanceDue().signum() <= 0) {
            throw ApiException.conflict("BILL_ALREADY_PAID", "This bill is already fully paid.");
        }
        if (amount.compareTo(bill.getBalanceDue()) > 0) {
            throw ApiException.badRequest("AMOUNT_EXCEEDS_BALANCE",
                    "The amount is more than the bill still owes (" + bill.getBalanceDue().toPlainString() + ").");
        }
    }

    /** Adds an approved amount to the bill (the only place a bill's paid amount changes). */
    private void apply(TenantBill bill, BigDecimal amount) {
        BigDecimal paid = bill.getAmountPaid().add(amount);
        BigDecimal balance = bill.getTotalDue().subtract(paid);
        bill.setAmountPaid(paid);
        bill.setBalanceDue(balance.signum() < 0 ? BigDecimal.ZERO : balance);
        bill.setPaymentStatus(balance.signum() <= 0 ? TenantBill.PaymentStatus.PAID
                : TenantBill.PaymentStatus.PARTIAL);
        bills.save(bill);
    }

    private PaymentResponse response(Payment p) {
        TenantBill bill = bills.findById(p.getBillId()).orElse(null);
        return PaymentResponse.from(p, bill == null ? null : state(bill), extra(p, bill));
    }

    /**
     * Batch 31: what the app shows beside a payment - whether it was sent again
     * (and why the earlier one was rejected), the receipt's type and name, the
     * bill month and the tenant's name.
     */
    private PaymentResponse.Extra extra(Payment p, TenantBill bill) {
        UUID replacedBy = p.getStatus() == Status.REJECTED
                ? payments.findFirstByReplacesPaymentId(p.getId()).map(Payment::getId).orElse(null)
                : null;
        String previousReason = p.getReplacesPaymentId() == null ? null
                : payments.findById(p.getReplacesPaymentId()).map(Payment::getRejectionReason).orElse(null);
        StoredFile proof = p.getProofFileId() == null ? null : files.findById(p.getProofFileId()).orElse(null);
        TenantBill b = bill != null && bill.getId() != null && bill.getId().equals(p.getBillId()) ? bill
                : bills.findById(p.getBillId()).orElse(null);
        String appliedMonth = p.getAppliedBillId() == null ? null
                : bills.findById(p.getAppliedBillId()).map(TenantBill::getBillingMonthBs).orElse(null);
        return new PaymentResponse.Extra(replacedBy, previousReason,
                proof == null ? null : proof.getContentType(),
                proof == null ? null : proof.getOriginalName(),
                b == null ? null : b.getBillingMonthBs(),
                tenantFullName(p.getMembershipId()), appliedMonth);
    }

    private String tenantFullName(UUID membershipId) {
        return memberships.findById(membershipId)
                .flatMap(m -> profiles.findById(m.getTenantProfileId()))
                .map(tp -> tp.getFullName()).orElse(null);
    }

    private static BillState state(TenantBill b) {
        return new BillState(b.getTotalDue(), b.getAmountPaid(), b.getBalanceDue(), b.getPaymentStatus().name());
    }

    private static void validateDate(String bs) {
        if (!BsCalendar.isValid(bs)) {
            throw ApiException.badRequest("INVALID_DATE", "The payment date is not a valid BS date.");
        }
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    /** " · Name" of the tenant of a tenancy, or "" when unknown. */
    private String tenantName(UUID membershipId) {
        return memberships.findById(membershipId)
                .flatMap(m -> profiles.findById(m.getTenantProfileId()))
                .map(tp -> " · " + tp.getFullName()).orElse("");
    }
}
