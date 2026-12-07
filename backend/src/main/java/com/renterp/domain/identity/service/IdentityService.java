package com.renterp.domain.identity.service;

import com.renterp.common.exception.ApiException;
import com.renterp.domain.auth.entity.User;
import com.renterp.domain.auth.entity.User.UserRole;
import com.renterp.domain.auth.repository.UserRepository;
import com.renterp.domain.auth.security.AccessGuard;
import com.renterp.domain.auth.security.AuthUser;
import com.renterp.domain.file.entity.StoredFile;
import com.renterp.domain.file.entity.StoredFile.FilePurpose;
import com.renterp.domain.file.repository.StoredFileRepository;
import com.renterp.domain.identity.dto.AdminOwnerIdentityResponse;
import com.renterp.domain.identity.dto.AdminTenantKycResponse;
import com.renterp.domain.identity.dto.AdminReverificationResponse;
import com.renterp.domain.identity.entity.IdentityReverificationRequest;
import com.renterp.domain.identity.repository.IdentityReverificationRepository;
import com.renterp.domain.tenancy.entity.TenantKyc;
import com.renterp.domain.tenancy.service.TenantProfileLinker;
import com.renterp.domain.identity.dto.IdentityResponse;
import com.renterp.domain.identity.dto.SubmitIdentityRequest;
import com.renterp.domain.identity.entity.OwnerIdentity;
import com.renterp.domain.identity.repository.OwnerIdentityRepository;
import com.renterp.domain.tenancy.dto.CreateTenantProfileRequest;
import com.renterp.domain.tenancy.dto.SubmitKycRequest;
import com.renterp.domain.tenancy.entity.TenantProfile;
import com.renterp.domain.tenancy.repository.TenantKycRepository;
import com.renterp.domain.tenancy.repository.TenantProfileRepository;
import com.renterp.domain.tenancy.service.TenantProfileService;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * The signed-in user's ID document + selfie ("Verify identity").
 *
 * <ul>
 *   <li><b>Tenants</b> go through the existing KYC record (tenant_kyc), which has
 *       a review flow. A tenant has no profile until they join a property, so the
 *       profile is created here on first submission (same as joining does).</li>
 *   <li><b>Owners</b> are stored in owner_identity. Nothing reviews it; it is kept so
 *       a developer / admin can read it later.</li>
 * </ul>
 * The photos must be the caller's own uploads with the matching purpose, so one user
 * cannot attach another user's files.
 */
@Service
public class IdentityService {

    private static final Logger log = LogManager.getLogger(IdentityService.class);

    private final AccessGuard guard;
    private final OwnerIdentityRepository owners;
    private final StoredFileRepository files;
    private final UserRepository users;
    private final TenantProfileRepository profiles;
    private final TenantProfileService profileService;
    private final TenantKycRepository kycRepository;
    private final TenantProfileLinker linker;
    private final IdentityReverificationRepository reverifications;

    private static final List<IdentityReverificationRequest.Status> OPEN =
            List.of(IdentityReverificationRequest.Status.PENDING, IdentityReverificationRequest.Status.APPROVED);

    public IdentityService(AccessGuard guard, OwnerIdentityRepository owners, StoredFileRepository files,
                           UserRepository users, TenantProfileRepository profiles,
                           TenantProfileService profileService, TenantKycRepository kycRepository,
                           TenantProfileLinker linker, IdentityReverificationRepository reverifications) {
        this.reverifications = reverifications;
        this.linker = linker;
        this.guard = guard;
        this.owners = owners;
        this.files = files;
        this.users = users;
        this.profiles = profiles;
        this.profileService = profileService;
        this.kycRepository = kycRepository;
    }

    @Transactional(readOnly = true)
    public IdentityResponse mine() {
        return mine(null);
    }

    /**
     * One account can be an owner of its own property and a tenant in someone
     * else's (owner, 4 Dec), so the app says which side it is on: {@code side}
     * TENANT or OWNER. Without it the account's sign-up role decides, as before.
     */
    @Transactional(readOnly = true)
    public IdentityResponse mine(String side) {
        AuthUser user = guard.requireUser();
        if (asTenant(user, side)) {
            return profiles.findByUserId(user.userId())
                    .flatMap(p -> kycRepository.findByTenantProfileId(p.getId()))
                    .map(k -> new IdentityResponse(true, "TENANT", k.getStatus().name(), k.getIdType().name(),
                            IdentityResponse.mask(k.getIdNumber()), null, null, null,
                            k.getSubmittedAt(), k.getRejectionReason(), null,
                            k.getStatus() == TenantKyc.KycStatus.REJECTED || k.getStatus() == TenantKyc.KycStatus.FLAGGED))
                    .orElse(IdentityResponse.none("TENANT"));
        }
        return ownerResponse(user.userId());
    }

    /** Batch 33: the owner's stored identity with their latest re-verification request. */
    private IdentityResponse ownerResponse(UUID userId) {
        return owners.findById(userId)
                .map(o -> toOwnerResponse(o, latestRequest(userId).orElse(null)))
                .orElse(IdentityResponse.none("OWNER"));
    }

    private java.util.Optional<IdentityReverificationRequest> latestRequest(UUID userId) {
        return reverifications.findFirstByUserIdAndSideOrderByRequestedAtDesc(
                userId, IdentityReverificationRequest.Side.OWNER);
    }

    @Transactional
    public IdentityResponse submit(SubmitIdentityRequest req) {
        return submit(req, null);
    }

    /** Submit the ID for the side the app is on (see {@link #mine(String)}). */
    @Transactional
    public IdentityResponse submit(SubmitIdentityRequest req, String side) {
        AuthUser user = guard.requireUser();
        boolean tenant = asTenant(user, side);
        requireOwnFile(user, req.idFrontFileId(), FilePurpose.KYC_ID_FRONT);
        requireOwnFile(user, req.selfieFileId(), FilePurpose.KYC_SELFIE);
        if (req.idBackFileId() != null) {
            requireOwnFile(user, req.idBackFileId(), FilePurpose.KYC_ID_BACK);
        }
        String idNumber = req.idNumber().trim();

        if (tenant) {
            submitTenant(user, req, idNumber);
            log.info("Tenant identity submitted — user: {}", user.userId());
            return mine("TENANT");
        }

        // Batch 33: verified documents are replaced only through an approved
        // re-verification request; the replaced files are kept on the request.
        OwnerIdentity existing = owners.findById(user.userId()).orElse(null);
        IdentityReverificationRequest approved = null;
        if (existing != null) {
            IdentityReverificationRequest open = reverifications.findFirstByUserIdAndSideAndStatusIn(
                    user.userId(), IdentityReverificationRequest.Side.OWNER, OPEN).orElse(null);
            if (open == null || open.getStatus() != IdentityReverificationRequest.Status.APPROVED) {
                throw ApiException.conflict(open == null ? "IDENTITY_ALREADY_SUBMITTED" : "REVERIFICATION_PENDING",
                        open == null
                                ? "Your identity is already submitted. Request re-verification to update it."
                                : "Your re-verification request is waiting for review.");
            }
            approved = open;
            approved.setPreviousIdType(existing.getIdType().name());
            approved.setPreviousIdFrontFileId(existing.getIdFrontFileId());
            approved.setPreviousIdBackFileId(existing.getIdBackFileId());
            approved.setPreviousSelfieFileId(existing.getSelfieFileId());
        }
        OwnerIdentity row = existing != null ? existing
                : OwnerIdentity.builder().userId(user.userId()).build();
        row.setReviewStatus(OwnerIdentity.ReviewStatus.SUBMITTED);
        row.setReviewedAt(null);
        row.setReviewedBy(null);
        row.setReviewNote(null);
        row.setIdType(req.idType());
        row.setIdNumber(idNumber);
        row.setIdFrontFileId(req.idFrontFileId());
        row.setIdBackFileId(req.idBackFileId());
        row.setSelfieFileId(req.selfieFileId());
        row.setSubmittedAt(Instant.now());
        owners.saveAndFlush(row);
        if (approved != null) {
            approved.setStatus(IdentityReverificationRequest.Status.COMPLETED);
            approved.setCompletedAt(Instant.now());
            reverifications.save(approved);
        }
        log.info("Owner identity stored — user: {}, replaced: {}", user.userId(), approved != null);
        return toOwnerResponse(row, approved);
    }

    // ── Re-verification (batch 33) ──────────────────────────────────────────

    /**
     * A verified owner asks to replace their documents. Refused while one is
     * already open (PENDING or APPROVED), and when nothing is stored yet. The
     * documents stay read-only until a developer / admin approves it.
     */
    @Transactional
    public IdentityResponse requestReverification(String reason, String side) {
        AuthUser user = guard.requireUser();
        if (asTenant(user, side)) {
            throw ApiException.badRequest("NOT_SUPPORTED",
                    "A tenant ID that was not accepted can simply be sent again.");
        }
        if (owners.findById(user.userId()).isEmpty()) {
            throw ApiException.conflict("IDENTITY_NOT_SUBMITTED", "Submit your identity first.");
        }
        if (reverifications.findFirstByUserIdAndSideAndStatusIn(
                user.userId(), IdentityReverificationRequest.Side.OWNER, OPEN).isPresent()) {
            throw ApiException.conflict("REVERIFICATION_ALREADY_REQUESTED",
                    "You have already requested re-verification.");
        }
        String r = reason == null || reason.isBlank() ? null : reason.trim();
        try {
            reverifications.saveAndFlush(IdentityReverificationRequest.builder()
                    .userId(user.userId())
                    .side(IdentityReverificationRequest.Side.OWNER)
                    .reason(r)
                    .requestedAt(Instant.now())
                    .build());
        } catch (org.springframework.dao.DataIntegrityViolationException e) {
            // uq_reverify_open: a second tap at the same moment.
            throw ApiException.conflict("REVERIFICATION_ALREADY_REQUESTED",
                    "You have already requested re-verification.");
        }
        log.info("Identity re-verification requested — user: {}", user.userId());
        return ownerResponse(user.userId());
    }

    /** Developer / admin: re-verification requests, newest first, optionally one status. */
    @Transactional(readOnly = true)
    public List<AdminReverificationResponse> adminReverifications(String status, int page, int size) {
        guard.requireAdmin();
        PageRequest pr = PageRequest.of(Math.max(page, 0), Math.min(Math.max(size, 1), 200),
                Sort.by(Sort.Direction.DESC, "requestedAt"));
        List<IdentityReverificationRequest> rows;
        if (status == null || status.isBlank()) {
            rows = reverifications.findAll(pr).getContent();
        } else {
            try {
                rows = reverifications.findByStatus(IdentityReverificationRequest.Status.valueOf(
                        status.trim().toUpperCase(java.util.Locale.ROOT)), pr).getContent();
            } catch (IllegalArgumentException e) {
                throw ApiException.badRequest("INVALID_STATUS",
                        "status must be PENDING, APPROVED, REJECTED, COMPLETED or CANCELLED.");
            }
        }
        Map<UUID, User> byId = users.findAllById(rows.stream().map(IdentityReverificationRequest::getUserId).toList())
                .stream().collect(Collectors.toMap(User::getId, Function.identity()));
        return rows.stream().map(r -> {
            User u = byId.get(r.getUserId());
            return new AdminReverificationResponse(r.getId(), r.getUserId(), u == null ? null : u.getName(),
                    u == null ? null : u.getPhone(), r.getSide().name(), r.getStatus().name(), r.getReason(),
                    r.getRequestedAt(), r.getDecidedAt(), r.getDecidedBy(), r.getDecisionNote(), r.getCompletedAt());
        }).toList();
    }

    /** Developer / admin: approve (the user may upload new documents once) or reject a PENDING request. */
    @Transactional
    public AdminReverificationResponse decideReverification(UUID id, boolean approve, String note) {
        AuthUser admin = guard.requireUser();
        guard.requireAdmin();
        IdentityReverificationRequest r = reverifications.findById(id)
                .orElseThrow(() -> ApiException.notFound("REVERIFICATION_NOT_FOUND", "Request not found."));
        if (r.getStatus() != IdentityReverificationRequest.Status.PENDING) {
            throw ApiException.conflict("REVERIFICATION_ALREADY_DECIDED",
                    "This request is already " + r.getStatus().name().toLowerCase(java.util.Locale.ROOT) + ".");
        }
        String n = note == null || note.isBlank() ? null : note.trim();
        if (!approve && n == null) {
            throw ApiException.badRequest("NOTE_REQUIRED", "Say why the request is rejected.");
        }
        r.setStatus(approve ? IdentityReverificationRequest.Status.APPROVED : IdentityReverificationRequest.Status.REJECTED);
        r.setDecidedAt(Instant.now());
        r.setDecidedBy(admin.userId());
        r.setDecisionNote(n);
        reverifications.save(r);
        log.info("Identity re-verification {} — request: {}, user: {}", approve ? "approved" : "rejected", id, r.getUserId());
        User u = users.findById(r.getUserId()).orElse(null);
        return new AdminReverificationResponse(r.getId(), r.getUserId(), u == null ? null : u.getName(),
                u == null ? null : u.getPhone(), r.getSide().name(), r.getStatus().name(), r.getReason(),
                r.getRequestedAt(), r.getDecidedAt(), r.getDecidedBy(), r.getDecisionNote(), r.getCompletedAt());
    }

    /** Developer / admin view: stored owner identities, newest first, with full ID numbers. */
    @Transactional(readOnly = true)
    public List<AdminOwnerIdentityResponse> adminList(int page, int size) {
        guard.requireAdmin();
        List<OwnerIdentity> rows = owners.findAll(
                PageRequest.of(Math.max(page, 0), Math.min(Math.max(size, 1), 200),
                        Sort.by(Sort.Direction.DESC, "submittedAt"))).getContent();
        Map<UUID, User> byId = users.findAllById(rows.stream().map(OwnerIdentity::getUserId).toList())
                .stream().collect(Collectors.toMap(User::getId, Function.identity()));
        return rows.stream().map(r -> {
            User u = byId.get(r.getUserId());
            return new AdminOwnerIdentityResponse(r.getUserId(), u == null ? null : u.getName(),
                    u == null ? null : u.getPhone(), r.getIdType().name(), r.getIdNumber(),
                    r.getIdFrontFileId(), r.getIdBackFileId(), r.getSelfieFileId(), r.getSubmittedAt());
        }).toList();
    }

    /**
     * Developer / admin view of tenant identity submissions (H6), newest first,
     * optionally only one status (PENDING = waiting for review). Decide with
     * POST /api/v1/tenant-profiles/{id}/kyc/approve | reject | flag.
     */
    @Transactional(readOnly = true)
    public List<AdminTenantKycResponse> adminTenantKyc(String status, int page, int size) {
        guard.requireAdmin();
        PageRequest pr = PageRequest.of(Math.max(page, 0), Math.min(Math.max(size, 1), 200),
                Sort.by(Sort.Direction.DESC, "submittedAt"));
        List<TenantKyc> rows;
        if (status == null || status.isBlank()) {
            rows = kycRepository.findAll(pr).getContent();
        } else {
            TenantKyc.KycStatus wanted;
            try {
                wanted = TenantKyc.KycStatus.valueOf(status.trim().toUpperCase(java.util.Locale.ROOT));
            } catch (IllegalArgumentException e) {
                throw ApiException.badRequest("INVALID_STATUS", "status must be PENDING, APPROVED, REJECTED or FLAGGED.");
            }
            rows = kycRepository.findByStatus(wanted, pr).getContent();
        }
        Map<UUID, TenantProfile> byProfile = profiles.findAllById(rows.stream().map(TenantKyc::getTenantProfileId).toList())
                .stream().collect(Collectors.toMap(TenantProfile::getId, Function.identity()));
        return rows.stream().map(k -> {
            TenantProfile p = byProfile.get(k.getTenantProfileId());
            return new AdminTenantKycResponse(k.getId(), k.getTenantProfileId(), p == null ? null : p.getUserId(),
                    p == null ? null : p.getFullName(), p == null ? null : p.getPhone(),
                    k.getIdType().name(), k.getIdNumber(), k.getIdFrontFileId(), k.getIdBackFileId(),
                    k.getSelfieFileId(), k.getStatus().name(), k.getSubmittedAt(), k.getVerifiedAt(),
                    k.getVerifiedBy(), k.getRejectionReason(), k.getFlagReason());
        }).toList();
    }

    /** TENANT or OWNER from the app; missing = the account's sign-up role. */
    static boolean asTenant(AuthUser user, String side) {
        if (side == null || side.isBlank()) {
            return user.role() == UserRole.TENANT;
        }
        return switch (side.trim().toUpperCase(java.util.Locale.ROOT)) {
            case "TENANT" -> true;
            case "OWNER" -> false;
            default -> throw ApiException.badRequest("INVALID_SIDE", "side must be TENANT or OWNER.");
        };
    }

    private void submitTenant(AuthUser user, SubmitIdentityRequest req, String idNumber) {
        // C8: a profile the owner already created for this phone is used first.
        String phone = users.findById(user.userId()).map(User::getPhone).orElse(null);
        TenantProfile profile = linker.linkForUser(user.userId(), phone).orElse(null);
        UUID profileId;
        if (profile == null) {
            User u = users.findById(user.userId())
                    .orElseThrow(() -> ApiException.unauthorized("UNAUTHENTICATED", "Please log in to continue."));
            CreateTenantProfileRequest create = new CreateTenantProfileRequest();
            create.setUserId(u.getId());
            create.setFullName(u.getName() == null || u.getName().isBlank() ? u.getPhone() : u.getName());
            create.setPhone(u.getPhone());
            create.setPreferredLanguage(u.getPreferredLanguage());
            profileId = profileService.createProfile(create).getId();
        } else {
            profileId = profile.getId();
        }
        SubmitKycRequest kyc = new SubmitKycRequest();
        kyc.setIdType(req.idType());
        kyc.setIdNumber(idNumber);
        kyc.setIdFrontFileId(req.idFrontFileId());
        kyc.setIdBackFileId(req.idBackFileId());
        kyc.setSelfieFileId(req.selfieFileId());
        profileService.submitKyc(profileId, kyc);
    }

    /** A file the caller uploaded themselves, with the purpose this field needs. */
    private void requireOwnFile(AuthUser user, UUID fileId, FilePurpose expected) {
        StoredFile f = files.findByIdAndDeletedAtIsNull(fileId).orElseThrow(() -> ApiException.badRequest(
                "FILE_NOT_FOUND", "One of the photos could not be found. Upload it again."));
        if (!user.userId().equals(f.getOwnerUserId()) || f.getPurpose() != expected) {
            throw ApiException.badRequest("FILE_INVALID",
                    "One of the photos is not valid for this step. Upload it again.");
        }
    }

    private static IdentityResponse toOwnerResponse(OwnerIdentity o, IdentityReverificationRequest r) {
        IdentityResponse.Reverification rv = r == null ? null : new IdentityResponse.Reverification(
                r.getId(), r.getStatus().name(), r.getReason(), r.getRequestedAt(), r.getDecidedAt(),
                r.getDecisionNote());
        boolean canUpdate = r != null && r.getStatus() == IdentityReverificationRequest.Status.APPROVED;
        return new IdentityResponse(true, "OWNER", "SUBMITTED", o.getIdType().name(),
                IdentityResponse.mask(o.getIdNumber()), o.getIdFrontFileId(), o.getIdBackFileId(),
                o.getSelfieFileId(), o.getSubmittedAt(), null, rv, canUpdate);
    }
}
