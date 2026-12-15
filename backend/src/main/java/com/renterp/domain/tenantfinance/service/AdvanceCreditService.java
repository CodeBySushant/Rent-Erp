package com.renterp.domain.tenantfinance.service;

import com.renterp.common.exception.ApiException;
import com.renterp.common.util.BsCalendar;
import com.renterp.domain.auth.security.AccessGuard;
import com.renterp.domain.auth.security.AuthUser;
import com.renterp.domain.file.entity.StoredFile;
import com.renterp.domain.file.entity.StoredFile.FilePurpose;
import com.renterp.domain.file.repository.StoredFileRepository;
import com.renterp.domain.file.service.FileService;
import com.renterp.domain.notification.entity.Notification;
import com.renterp.domain.notification.service.NotificationService;
import com.renterp.domain.tenancy.entity.TenantProfile;
import com.renterp.domain.tenancy.entity.TenantPropertyMembership;
import com.renterp.domain.tenancy.entity.TenantPropertyMembership.MembershipStatus;
import com.renterp.domain.tenancy.repository.TenantProfileRepository;
import com.renterp.domain.tenancy.repository.TenantPropertyMembershipRepository;
import com.renterp.domain.tenantfinance.dto.AdvanceCreditRequest;
import com.renterp.domain.tenantfinance.dto.AdvanceCreditResponse;
import com.renterp.domain.tenantfinance.entity.AdvanceCredit;
import com.renterp.domain.tenantfinance.entity.AdvanceCredit.Status;
import com.renterp.domain.tenantfinance.repository.AdvanceCreditRepository;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Batch 41 (CR-44): advance credit - money paid ahead, outside a bill.
 *
 * <p>A tenant records what they paid (from My room); the owner approves or
 * rejects it. The owner can also record it from the tenant's page, approved
 * at once. Approved credit is held for the next bill generated (monthly or
 * settlement): it pays the deposit shortfall first (CR-15), then the bill;
 * what is left carries forward. The deposit never pays bills.
 */
@Service
public class AdvanceCreditService {

    private static final Logger log = LogManager.getLogger(AdvanceCreditService.class);

    private final AdvanceCreditRepository credits;
    private final AdvanceCreditLedger ledger;
    private final TenantPropertyMembershipRepository memberships;
    private final TenantProfileRepository profiles;
    private final StoredFileRepository files;
    private final FileService fileService;
    private final AccessGuard guard;
    private final NotificationService notifier;

    public AdvanceCreditService(AdvanceCreditRepository credits, AdvanceCreditLedger ledger,
                                TenantPropertyMembershipRepository memberships, TenantProfileRepository profiles,
                                StoredFileRepository files, FileService fileService, AccessGuard guard,
                                NotificationService notifier) {
        this.credits = credits;
        this.ledger = ledger;
        this.memberships = memberships;
        this.profiles = profiles;
        this.files = files;
        this.fileService = fileService;
        this.guard = guard;
        this.notifier = notifier;
    }

    /**
     * Records advance paid. {@code byTenant}: the tenant's own record, waiting
     * for the owner; otherwise the owner's, approved at once.
     */
    @Transactional
    public AdvanceCreditResponse record(UUID membershipId, AdvanceCreditRequest req, boolean byTenant) {
        AuthUser user = guard.requireUser();
        TenantPropertyMembership m = memberships.findById(membershipId)
                .orElseThrow(() -> ApiException.notFound("TENANCY_NOT_FOUND", "Tenancy not found."));
        if (m.getStatus() != MembershipStatus.ACTIVE) {
            throw ApiException.conflict("TENANCY_ENDED", "This tenancy has ended. Advance can no longer be added.");
        }
        if (req.getPaidOnBs().compareTo(BsCalendar.today()) > 0) {
            throw ApiException.badRequest("DATE_IN_FUTURE", "The date cannot be in the future.");
        }
        if (byTenant && credits.existsByMembershipIdAndStatus(membershipId, Status.PENDING)) {
            throw ApiException.conflict("CREDIT_PENDING",
                    "Your earlier advance is still waiting for the owner. Wait for it, or cancel it first.");
        }
        UUID proofId = null;
        if (req.getProofFileId() != null) {
            StoredFile proof = files.findByIdAndDeletedAtIsNull(req.getProofFileId())
                    .filter(f -> f.getOwnerUserId().equals(user.userId()))
                    .orElseThrow(() -> ApiException.badRequest("PROOF_INVALID",
                            "The receipt must be a file you uploaded."));
            if (proof.getPurpose() != FilePurpose.PAYMENT_PROOF) {
                throw ApiException.badRequest("PROOF_INVALID", "Upload the receipt as a payment proof.");
            }
            proofId = fileService.attachToProperty(proof, m.getPropertyId()).getId();
        }
        AdvanceCredit c = credits.saveAndFlush(AdvanceCredit.builder()
                .membershipId(membershipId)
                .propertyId(m.getPropertyId())
                .amount(req.getAmount())
                .paidOnBs(req.getPaidOnBs())
                .method(req.getMethod())
                .reference(blankToNull(req.getReference()))
                .note(blankToNull(req.getNote()))
                .proofFileId(proofId)
                .recordedByTenant(byTenant)
                .status(byTenant ? Status.PENDING : Status.APPROVED)
                .submittedBy(user.userId())
                .decidedBy(byTenant ? null : user.userId())
                .decidedAt(byTenant ? null : Instant.now())
                .build());
        String name = tenantName(m);
        if (byTenant) {
            notifier.toPropertyStaff(m.getPropertyId(), Notification.Type.ADVANCE_CREDIT_SENT,
                    name + " · " + NotificationService.rs(c.getAmount()), "ADVANCE_CREDIT", c.getId());
        } else {
            notifier.toTenant(membershipId, Notification.Type.ADVANCE_CREDIT_APPROVED,
                    NotificationService.rs(c.getAmount()) + " · next bill", "ADVANCE_CREDIT", c.getId());
        }
        log.info("Advance credit recorded - membership: {}, amount: {}, by tenant: {}", membershipId,
                c.getAmount(), byTenant);
        return AdvanceCreditResponse.from(c, name);
    }

    /** Owner approves a tenant's record: held for the next bill. */
    @Transactional
    public AdvanceCreditResponse approve(UUID creditId) {
        AuthUser user = guard.requireUser();
        AdvanceCredit c = lockPending(creditId);
        TenantPropertyMembership m = memberships.findById(c.getMembershipId()).orElseThrow();
        if (m.getStatus() != MembershipStatus.ACTIVE) {
            throw ApiException.conflict("TENANCY_ENDED",
                    "This tenancy has ended. Reject it and settle it with the deposit refund.");
        }
        c.setStatus(Status.APPROVED);
        c.setDecidedBy(user.userId());
        c.setDecidedAt(Instant.now());
        credits.save(c);
        notifier.toTenant(c.getMembershipId(), Notification.Type.ADVANCE_CREDIT_APPROVED,
                NotificationService.rs(c.getAmount()) + " · next bill", "ADVANCE_CREDIT", c.getId());
        log.info("Advance credit approved - id: {}", creditId);
        return AdvanceCreditResponse.from(c, tenantName(m));
    }

    /** Owner rejects a tenant's record, with a reason the tenant sees. */
    @Transactional
    public AdvanceCreditResponse reject(UUID creditId, String reason) {
        AuthUser user = guard.requireUser();
        AdvanceCredit c = lockPending(creditId);
        String why = blankToNull(reason);
        if (why != null && why.length() > 300) {
            why = why.substring(0, 300);
        }
        c.setStatus(Status.REJECTED);
        c.setRejectReason(why);
        c.setDecidedBy(user.userId());
        c.setDecidedAt(Instant.now());
        credits.save(c);
        notifier.toTenant(c.getMembershipId(), Notification.Type.ADVANCE_CREDIT_REJECTED,
                NotificationService.rs(c.getAmount()) + (why == null ? "" : " · " + why), "ADVANCE_CREDIT",
                c.getId());
        log.info("Advance credit rejected - id: {}", creditId);
        return AdvanceCreditResponse.from(c, memberships.findById(c.getMembershipId()).map(this::tenantName)
                .orElse(""));
    }

    /** The tenant takes back their own record while it waits. */
    @Transactional
    public AdvanceCreditResponse cancel(UUID creditId) {
        AdvanceCredit c = lockPending(creditId);
        c.setStatus(Status.CANCELLED);
        c.setDecidedAt(Instant.now());
        credits.save(c);
        log.info("Advance credit cancelled by the tenant - id: {}", creditId);
        return AdvanceCreditResponse.from(c, memberships.findById(c.getMembershipId()).map(this::tenantName)
                .orElse(""));
    }

    @Transactional(readOnly = true)
    public AdvanceCreditResponse.Summary forMembership(UUID membershipId) {
        String name = memberships.findById(membershipId).map(this::tenantName).orElse("");
        List<AdvanceCreditResponse> items = credits.findByMembershipIdOrderByCreatedAtDesc(membershipId).stream()
                .map(c -> AdvanceCreditResponse.from(c, name)).toList();
        return new AdvanceCreditResponse.Summary(membershipId, ledger.approved(membershipId),
                ledger.used(membershipId), ledger.available(membershipId),
                items.stream().anyMatch(i -> "PENDING".equals(i.status())), items);
    }

    /** Owner: the tenants' records waiting for a decision. */
    @Transactional(readOnly = true)
    public List<AdvanceCreditResponse> pendingForProperty(UUID propertyId) {
        return credits.findByPropertyIdAndStatusOrderByCreatedAtAsc(propertyId, Status.PENDING).stream()
                .map(c -> AdvanceCreditResponse.from(c,
                        memberships.findById(c.getMembershipId()).map(this::tenantName).orElse("")))
                .toList();
    }

    /** The tenancy an advance credit belongs to (for access checks). */
    @Transactional(readOnly = true)
    public UUID membershipOf(UUID creditId) {
        return credits.findById(creditId)
                .orElseThrow(() -> ApiException.notFound("CREDIT_NOT_FOUND", "Advance not found."))
                .getMembershipId();
    }

    private AdvanceCredit lockPending(UUID creditId) {
        AdvanceCredit c = credits.findByIdForUpdate(creditId)
                .orElseThrow(() -> ApiException.notFound("CREDIT_NOT_FOUND", "Advance not found."));
        if (c.getStatus() != Status.PENDING) {
            throw ApiException.conflict("CREDIT_NOT_PENDING", "This advance was already decided.");
        }
        return c;
    }

    private String tenantName(TenantPropertyMembership m) {
        return profiles.findById(m.getTenantProfileId()).map(TenantProfile::getFullName).orElse("");
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }
}
