package com.renterp.domain.file.service;

import com.renterp.common.exception.ApiException;
import com.renterp.domain.auth.repository.UserRepository;
import com.renterp.domain.auth.security.AccessGuard;
import com.renterp.domain.auth.security.AuthUser;
import com.renterp.domain.file.dto.FileResponse;
import com.renterp.domain.file.entity.StoredFile;
import com.renterp.domain.file.entity.StoredFile.FilePurpose;
import com.renterp.domain.file.repository.StoredFileRepository;
import com.renterp.domain.file.storage.FileStorage;
import com.renterp.domain.propertyaccess.entity.PropertyAccess.AccessRole;
import com.renterp.domain.tenancy.entity.TenantPropertyMembership.MembershipStatus;
import com.renterp.domain.tenancy.repository.JoinRequestRepository;
import com.renterp.domain.tenancy.repository.TenantProfileRepository;
import com.renterp.domain.tenancy.repository.TenantPropertyMembershipRepository;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.HexFormat;
import java.util.UUID;

/**
 * Uploads and downloads. Rules:
 * <ul>
 *   <li>Only signed-in users upload; the uploader owns the file.</li>
 *   <li>The type comes from the bytes (JPEG, PNG, WebP, PDF); photos-only
 *       purposes refuse PDF. Size is capped by {@code app.files.max-bytes}.</li>
 *   <li>The storage key is generated here; the client's file name is kept only
 *       for display, stripped of any path.</li>
 *   <li>A file may be tied to a property. The uploader must have access to it,
 *       or be a tenant with a membership or join request there; a payment QR
 *       needs owner/manager rights.</li>
 *   <li>Readers: the uploader, an admin, anyone with access to the file's
 *       property, and - for a payment QR only - the property's active tenants.
 *       A profile photo that is its owner's current photo may also be read by
 *       the owners and managers of any property where that person has a
 *       tenancy or a join request. Everything else is 403; files are never
 *       public.</li>
 * </ul>
 */
@Service
public class FileService {

    private static final Logger log = LogManager.getLogger(FileService.class);

    private final StoredFileRepository files;
    private final FileStorage storage;
    private final AccessGuard guard;
    private final TenantProfileRepository profiles;
    private final TenantPropertyMembershipRepository memberships;
    private final JoinRequestRepository joinRequests;
    private final UserRepository users;
    private final com.renterp.domain.property.repository.PropertyRepository properties;
    private final long maxBytes;
    private final int maxUploadsPerDay;
    private final long maxTotalBytesPerUser;

    public FileService(StoredFileRepository files, FileStorage storage, AccessGuard guard,
                       TenantProfileRepository profiles,
                       TenantPropertyMembershipRepository memberships,
                       JoinRequestRepository joinRequests,
                       UserRepository users,
                       com.renterp.domain.property.repository.PropertyRepository properties,
                       @Value("${app.files.max-bytes:5242880}") long maxBytes,
                       @Value("${app.files.max-uploads-per-day:100}") int maxUploadsPerDay,
                       @Value("${app.files.max-total-mb-per-user:500}") long maxTotalMbPerUser) {
        this.maxUploadsPerDay = maxUploadsPerDay;
        this.maxTotalBytesPerUser = maxTotalMbPerUser * 1024L * 1024L;
        this.files = files;
        this.storage = storage;
        this.guard = guard;
        this.profiles = profiles;
        this.memberships = memberships;
        this.joinRequests = joinRequests;
        this.users = users;
        this.properties = properties;
        this.maxBytes = maxBytes;
    }

    public FileResponse upload(MultipartFile file, FilePurpose purpose, UUID propertyId) {
        AuthUser user = guard.requireUser();
        if (file == null || file.isEmpty()) {
            throw ApiException.badRequest("FILE_EMPTY", "Choose a file to upload.");
        }
        if (file.getSize() > maxBytes) {
            throw tooLarge();
        }
        requireWithinPurposeLimit(purpose, file.getSize());
        if (propertyId != null) {
            requireCanAttach(user, purpose, propertyId);
        }
        requireWithinQuota(user, file.getSize());

        byte[] bytes;
        try {
            bytes = file.getBytes();
        } catch (IOException e) {
            throw ApiException.badRequest("FILE_UNREADABLE", "The file could not be read. Try again.");
        }
        if (bytes.length == 0) {
            throw ApiException.badRequest("FILE_EMPTY", "Choose a file to upload.");
        }
        if (bytes.length > maxBytes) {
            throw tooLarge();
        }
        requireWithinPurposeLimit(purpose, bytes.length);
        String type = FileTypeSniffer.detect(bytes).orElseThrow(() -> ApiException.badRequest(
                "FILE_TYPE_NOT_ALLOWED", "Only JPG, PNG, WebP or PDF files can be uploaded."));
        if (purpose.imagesOnly() && FileTypeSniffer.PDF.equals(type)) {
            throw ApiException.badRequest("FILE_TYPE_NOT_ALLOWED", "This upload must be a photo (JPG, PNG or WebP).");
        }

        ZonedDateTime now = ZonedDateTime.now(ZoneOffset.UTC);
        String key = String.format("%04d/%02d/%s", now.getYear(), now.getMonthValue(), UUID.randomUUID());
        try (InputStream in = new ByteArrayInputStream(bytes)) {
            storage.store(key, in, bytes.length, type);
        } catch (IOException e) {
            log.error("Storing upload failed — key: {}", key, e);
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "STORAGE_UNAVAILABLE",
                    "The file could not be saved right now. Try again.");
        }

        try {
            StoredFile saved = files.save(StoredFile.builder()
                    .ownerUserId(user.userId())
                    .propertyId(propertyId)
                    .purpose(purpose)
                    .contentType(type)
                    .sizeBytes(bytes.length)
                    .sha256(sha256(bytes))
                    .storageKey(key)
                    .originalName(cleanName(file.getOriginalFilename()))
                    .createdAt(Instant.now())
                    .build());
            log.info("File uploaded — id: {}, purpose: {}, type: {}, bytes: {}",
                    saved.getId(), purpose, type, bytes.length);
            return FileResponse.from(saved);
        } catch (RuntimeException e) {
            // The metadata row is the only pointer to the bytes: without it they are orphaned.
            deleteQuietly(key);
            throw e;
        }
    }

    public FileResponse metadata(UUID id) {
        return FileResponse.from(readable(id));
    }

    /** The file and an open stream of its bytes; the caller closes the stream. */
    public Download download(UUID id) {
        StoredFile f = readable(id);
        try {
            return new Download(f, storage.open(f.getStorageKey()));
        } catch (IOException e) {
            log.error("Stored bytes missing — file: {}, key: {}", f.getId(), f.getStorageKey(), e);
            throw ApiException.notFound("FILE_NOT_FOUND", "This file is no longer available.");
        }
    }

    public void delete(UUID id) {
        AuthUser user = guard.requireUser();
        StoredFile f = files.findByIdAndDeletedAtIsNull(id)
                .orElseThrow(() -> ApiException.notFound("FILE_NOT_FOUND", "File not found."));
        if (!user.isAdmin() && !user.userId().equals(f.getOwnerUserId())) {
            throw ApiException.forbidden("Only the person who uploaded a file can delete it.");
        }
        f.setDeletedAt(Instant.now());
        files.save(f);
        // A deleted photo is no longer anyone's profile photo.
        if (f.getPurpose() == FilePurpose.PROFILE_PHOTO) {
            users.findById(f.getOwnerUserId())
                    .filter(u -> f.getId().equals(u.getPhotoFileId()))
                    .ifPresent(u -> {
                        u.setPhotoFileId(null);
                        users.save(u);
                    });
        }
        deleteQuietly(f.getStorageKey());
        log.info("File deleted — id: {}", id);
    }

    public record Download(StoredFile file, InputStream content) {
    }

    /**
     * Deletes a file that the system itself replaced (an agreement swapped for
     * a new one), whoever uploaded it: marked deleted now, bytes removed once
     * the transaction commits, so a rolled-back change keeps its file.
     */
    public void discard(UUID id) {
        files.findByIdAndDeletedAtIsNull(id).ifPresent(f -> {
            f.setDeletedAt(Instant.now());
            files.save(f);
            String key = f.getStorageKey();
            if (org.springframework.transaction.support.TransactionSynchronizationManager.isSynchronizationActive()) {
                org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization(
                        new org.springframework.transaction.support.TransactionSynchronization() {
                            @Override
                            public void afterCommit() {
                                deleteQuietly(key);
                            }
                        });
            } else {
                deleteQuietly(key);
            }
            log.info("File discarded — id: {}", id);
        });
    }

    /**
     * M21: per-user limits so one account cannot fill the disk - at most
     * {@code app.files.max-uploads-per-day} uploads in 24 hours and
     * {@code app.files.max-total-mb-per-user} MB kept in total. Admins are not
     * limited.
     */
    private void requireWithinQuota(AuthUser user, long incomingBytes) {
        if (user.isAdmin()) {
            return;
        }
        long today = files.countByOwnerUserIdAndCreatedAtAfter(user.userId(), Instant.now().minus(java.time.Duration.ofDays(1)));
        if (today >= maxUploadsPerDay) {
            throw ApiException.tooManyRequests("UPLOAD_LIMIT",
                    "You have uploaded too many files today. Try again tomorrow.");
        }
        if (files.totalBytesOf(user.userId()) + incomingBytes > maxTotalBytesPerUser) {
            throw ApiException.conflict("STORAGE_QUOTA_FULL",
                    "Your storage is full. Delete old files you no longer need.");
        }
    }

    /**
     * H5: ties an upload to the property it is used for (payment proof, meter
     * photo, request photo), so the property's owner and managers can open it.
     * An upload already tied to another property is refused. Returns the file.
     */
    /** Batch 38: deposit refunds, for the refund-proof read rule (set by Spring). */
    private com.renterp.domain.tenantfinance.repository.DepositRefundRepository refunds;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setRefunds(com.renterp.domain.tenantfinance.repository.DepositRefundRepository refunds) {
        this.refunds = refunds;
    }

    public StoredFile attachToProperty(StoredFile f, UUID propertyId) {
        if (f.getPropertyId() == null) {
            f.setPropertyId(propertyId);
            return files.save(f);
        }
        if (!f.getPropertyId().equals(propertyId)) {
            throw ApiException.badRequest("FILE_OTHER_PROPERTY", "This file was uploaded for a different property.");
        }
        return f;
    }

    // ── Rules ───────────────────────────────────────────────────────────────

    private StoredFile readable(UUID id) {
        AuthUser user = guard.requireUser();
        StoredFile f = files.findByIdAndDeletedAtIsNull(id)
                .orElseThrow(() -> ApiException.notFound("FILE_NOT_FOUND", "File not found."));
        if (!canRead(user, f)) {
            throw ApiException.forbidden("You do not have access to this file.");
        }
        return f;
    }

    private boolean canRead(AuthUser user, StoredFile f) {
        if (user.isAdmin() || user.userId().equals(f.getOwnerUserId())) {
            return true;
        }
        if (f.getPurpose() == FilePurpose.PROFILE_PHOTO) {
            return canSeeProfilePhoto(f);
        }
        // Batch 38: the tenant may open the proof of a deposit refund made to them.
        if (f.getPurpose() == FilePurpose.PAYMENT_PROOF && refunds != null
                && refunds.isProofForTenant(f.getId(), user.userId())) {
            return true;
        }
        // V30: the tenant of a tenancy may open that tenancy's agreement.
        if (f.getPurpose() == FilePurpose.AGREEMENT && isAgreementTenant(user, f)) {
            return true;
        }
        if (f.getPropertyId() == null) {
            return false;
        }
        if (guard.hasPropertyAccess(f.getPropertyId(), AccessRole.VIEW_ONLY)) {
            return true;
        }
        // Tenants pay by scanning the owner's QR, so they may see that one file type.
        return f.getPurpose() == FilePurpose.PAYMENT_QR && isActiveTenant(user, f.getPropertyId());
    }

    /**
     * A tenant's current profile photo: visible to whoever can see a property
     * where that person has a tenancy (any status) or a join request — the
     * places the app shows them to an owner (tenant list, tenant detail, join
     * requests). An old or replaced photo is visible to nobody but its owner.
     *
     * A landlord's current photo (someone who owns an open property) is
     * visible to any signed-in user: tenants see it on "Property found" when
     * they look a property up by its code, before they have any tie to it
     * (owner, 13 Nov). Its URL is only handed out by that lookup and the
     * tenant's own stay.
     */
    private boolean canSeeProfilePhoto(StoredFile f) {
        boolean current = users.findById(f.getOwnerUserId())
                .map(u -> f.getId().equals(u.getPhotoFileId()))
                .orElse(false);
        if (!current) {
            return false;
        }
        if (properties.existsByOwnerUserIdAndActiveTrue(f.getOwnerUserId())) {
            return true;
        }
        return profiles.findByUserId(f.getOwnerUserId())
                .map(p -> {
                    java.util.Set<UUID> props = new java.util.HashSet<>(
                            memberships.findPropertyIdsByTenantProfileId(p.getId()));
                    props.addAll(joinRequests.findPropertyIdsByTenantProfileId(p.getId()));
                    return props.stream().anyMatch(id -> guard.hasPropertyAccess(id, AccessRole.VIEW_ONLY));
                })
                .orElse(false);
    }

    private void requireCanAttach(AuthUser user, FilePurpose purpose, UUID propertyId) {
        if (user.isAdmin()) {
            return;
        }
        if (purpose == FilePurpose.PAYMENT_QR) {
            guard.requirePropertyAccess(propertyId, AccessRole.MANAGER);
            return;
        }
        if (guard.hasPropertyAccess(propertyId, AccessRole.VIEW_ONLY) || isTenantOf(user, propertyId)) {
            return;
        }
        throw ApiException.forbidden("You do not have access to this property.");
    }

    /** V30: [f] is the agreement of a tenancy of the caller's tenant profile. */
    private boolean isAgreementTenant(AuthUser user, StoredFile f) {
        return profiles.findByUserId(user.userId())
                .map(p -> memberships.existsByAgreementFileIdAndTenantProfileId(f.getId(), p.getId()))
                .orElse(false);
    }

    /** A membership (any status) or a join request at this property. */
    private boolean isTenantOf(AuthUser user, UUID propertyId) {
        return profiles.findByUserId(user.userId())
                .map(p -> memberships.findPropertyIdsByTenantProfileId(p.getId()).contains(propertyId)
                        || joinRequests.findPropertyIdsByTenantProfileId(p.getId()).contains(propertyId))
                .orElse(false);
    }

    private boolean isActiveTenant(AuthUser user, UUID propertyId) {
        return profiles.findByUserId(user.userId())
                .flatMap(p -> memberships.findByTenantProfileIdAndPropertyIdAndStatus(
                        p.getId(), propertyId, MembershipStatus.ACTIVE))
                .isPresent();
    }

    // ── Helpers ─────────────────────────────────────────────────────────────

    /** Batch 33: some purposes have a lower cap (a property photo: 2 MB). */
    static void requireWithinPurposeLimit(FilePurpose purpose, long size) {
        long cap = purpose.maxBytes();
        if (cap > 0 && size > cap) {
            throw new ApiException(HttpStatus.PAYLOAD_TOO_LARGE, "FILE_TOO_LARGE",
                    "This photo can be at most " + (cap / (1024 * 1024)) + " MB.");
        }
    }

    private ApiException tooLarge() {
        return new ApiException(HttpStatus.PAYLOAD_TOO_LARGE, "FILE_TOO_LARGE",
                "Files can be at most " + (maxBytes / (1024 * 1024)) + " MB.");
    }

    /** The client's name without any folder part or control characters, at most 100 characters. */
    static String cleanName(String name) {
        if (name == null) {
            return null;
        }
        String base = name.replace('\\', '/');
        base = base.substring(base.lastIndexOf('/') + 1);
        base = base.replaceAll("[\\p{Cntrl}\"<>|:*?]", "").trim();
        if (base.isEmpty()) {
            return null;
        }
        return base.length() > 100 ? base.substring(0, 100) : base;
    }

    private static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private void deleteQuietly(String key) {
        try {
            storage.delete(key);
        } catch (IOException | RuntimeException e) {
            log.warn("Could not remove stored bytes — key: {}", key, e);
        }
    }
}
