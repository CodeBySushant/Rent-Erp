package com.renterp.domain.meterreading.service;

import com.renterp.domain.notification.entity.Notification;
import com.renterp.domain.notification.service.NotificationService;
import com.renterp.domain.property.entity.Property;
import com.renterp.common.exception.ApiException;
import com.renterp.common.util.BsCalendar;
import com.renterp.domain.auth.security.AccessGuard;
import com.renterp.domain.auth.security.AuthUser;
import com.renterp.domain.file.entity.StoredFile;
import com.renterp.domain.file.entity.StoredFile.FilePurpose;
import com.renterp.domain.file.repository.StoredFileRepository;
import com.renterp.domain.meter.entity.Meter;
import com.renterp.domain.meter.entity.Meter.MeterStatus;
import com.renterp.domain.meter.entity.Meter.MeterType;
import com.renterp.domain.moveout.entity.MoveOut;
import com.renterp.domain.meter.entity.Meter.ReadingResponsibility;
import com.renterp.domain.meter.entity.MeterRoomCoverage;
import com.renterp.domain.meter.repository.MeterRepository;
import com.renterp.domain.meter.repository.MeterRoomCoverageRepository;
import com.renterp.domain.meterreading.dto.MeterReadingResponse;
import com.renterp.domain.meterreading.dto.ReadingDueResponse;
import com.renterp.domain.meterreading.dto.SubmitReadingRequest;
import com.renterp.domain.meterreading.dto.TenantReadingRequest;
import com.renterp.domain.meterreading.entity.MeterReading;
import com.renterp.domain.meterreading.entity.MeterReading.ReadingStatus;
import com.renterp.domain.meterreading.entity.MeterReading.ReadingType;
import com.renterp.domain.meterreading.repository.MeterReadingRepository;
import com.renterp.domain.meterreading.repository.MeterReadingSkipRepository;
import com.renterp.domain.meterreading.entity.MeterReadingSkip;
import com.renterp.domain.meterreading.dto.RejectReadingRequest;
import com.renterp.domain.meterreading.entity.MeterReadingRejection;
import com.renterp.domain.meterreading.repository.MeterReadingRejectionRepository;
import com.renterp.domain.structure.entity.Room;
import com.renterp.domain.structure.repository.RoomRepository;
import com.renterp.domain.tenancy.entity.RoomAssignment;
import com.renterp.domain.tenancy.entity.TenantProfile;
import com.renterp.domain.tenancy.entity.TenantPropertyMembership;
import com.renterp.domain.tenancy.entity.TenantPropertyMembership.MembershipStatus;
import com.renterp.domain.tenancy.repository.RoomAssignmentRepository;
import com.renterp.domain.tenancy.repository.TenantProfileRepository;
import com.renterp.domain.tenancy.repository.TenantPropertyMembershipRepository;
import jakarta.persistence.EntityManager;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;
import java.util.stream.Collectors;

/**
 * Readings for the current BS month: which meters still need one (owner),
 * which meters a tenant may read (tenant), and the tenant's own submission.
 *
 * A tenant may submit the monthly reading of a TENANT_SUPPLY meter when they
 * have an active tenancy at its property and the meter's responsibility lets
 * them: DESIGNATED_TENANT → they are the designated tenant; FIRST_SUBMISSION_WINS
 * → the meter covers one of their current rooms; LANDLORD_ONLY → never. Only
 * one reading per meter per month: the first submission wins and later ones
 * are refused. Tenant readings are always PENDING until the owner confirms.
 */
@Service
public class ReadingDueService {

    private final NotificationService notifier;
    private final AccessGuard guard;
    private final MeterRepository meters;
    private final MeterRoomCoverageRepository coverage;
    private final MeterReadingRepository readings;
    private final MeterReadingService readingService;
    private final RoomRepository rooms;
    private final TenantProfileRepository profiles;
    private final TenantPropertyMembershipRepository memberships;
    private final RoomAssignmentRepository assignments;
    private final StoredFileRepository files;
    private final EntityManager em;
    private final com.renterp.domain.property.repository.PropertyRepository properties;
    private final com.renterp.domain.file.service.FileService fileService;
    private final MeterReadingSkipRepository skips;
    private final MeterReadingRejectionRepository rejections;

    public ReadingDueService(MeterReadingRejectionRepository rejections, MeterReadingSkipRepository skips, AccessGuard guard, MeterRepository meters, MeterRoomCoverageRepository coverage,
                             MeterReadingRepository readings, MeterReadingService readingService,
                             RoomRepository rooms, TenantProfileRepository profiles,
                             TenantPropertyMembershipRepository memberships, RoomAssignmentRepository assignments,
                             StoredFileRepository files, EntityManager em, NotificationService notifier,
                             com.renterp.domain.property.repository.PropertyRepository properties,
                             com.renterp.domain.file.service.FileService fileService) {
        this.rejections = rejections;
        this.skips = skips;
        this.properties = properties;
        this.fileService = fileService;
        this.guard = guard;
        this.meters = meters;
        this.coverage = coverage;
        this.readings = readings;
        this.readingService = readingService;
        this.rooms = rooms;
        this.profiles = profiles;
        this.memberships = memberships;
        this.assignments = assignments;
        this.files = files;
        this.em = em;
        this.notifier = notifier;
    }

    /** Batch 40: the monthly reading tasks (set by Spring; null in plain unit tests). */
    private MonthlyTaskService monthlyTasks;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setMonthlyTasks(MonthlyTaskService monthlyTasks) {
        this.monthlyTasks = monthlyTasks;
    }

    /** Owner: every active meter of the property and its state this month. */
    @Transactional
    public List<ReadingDueResponse> dueForProperty(UUID propertyId) {
        if (monthlyTasks != null) {
            monthlyTasks.sync(propertyId);
        }
        Window w = window(propertyId);
        Set<UUID> occupied = occupiedRooms(propertyId);
        Set<UUID> tenants = activeProfiles(propertyId);
        return activeMeters(propertyId).stream()
                .map(m -> row(m, w, true, null, isVacant(m, occupied, tenants)))
                .toList();
    }

    /** Tenant: the meters of their active tenancies, with whether they may read each. */
    @Transactional
    public List<ReadingDueResponse> myMeters() {
        AuthUser user = guard.requireUser();
        Optional<TenantProfile> profile = profiles.findByUserId(user.userId());
        if (profile.isEmpty()) {
            return List.of();
        }
        List<ReadingDueResponse> out = new ArrayList<>();
        for (TenantPropertyMembership m : activeMemberships(profile.get().getId())) {
            if (monthlyTasks != null) {
                monthlyTasks.sync(m.getPropertyId());
            }
            Window w = window(m.getPropertyId());
            Set<UUID> myRooms = currentRooms(m.getId());
            for (Meter meter : activeMeters(m.getPropertyId())) {
                if (meter.getMeterType() != MeterType.TENANT_SUPPLY) {
                    continue;
                }
                boolean designated = profile.get().getId().equals(meter.getDesignatedTenantId());
                boolean covers = coveredRooms(meter.getId()).stream().anyMatch(myRooms::contains);
                if (!designated && !covers) {
                    continue;
                }
                String reason = refusal(meter, designated, covers);
                if (reason == null && readings.findLatestConfirmed(meter.getId()).isEmpty()) {
                    reason = "The owner must record this meter's first reading.";
                }
                if (reason == null && skipped(meter.getId(), w)) {
                    reason = SKIPPED_REASON;
                }
                if (reason == null) {
                    reason = w.notOpenReason();
                }
                out.add(row(meter, w, reason == null, reason, false));
            }
        }
        return out;
    }

    /** Tenant submits this month's reading of a meter they may read. */
    @Transactional
    public MeterReadingResponse submitOwn(UUID meterId, TenantReadingRequest req) {
        AuthUser user = guard.requireUser();
        TenantProfile profile = profiles.findByUserId(user.userId())
                .orElseThrow(() -> ApiException.forbidden("Only a tenant of this property can submit this reading."));
        Meter meter = meters.findById(meterId)
                .filter(x -> x.isActive() && x.getStatus() == MeterStatus.ACTIVE)
                .orElseThrow(() -> ApiException.notFound("METER_NOT_FOUND", "Meter not found."));
        TenantPropertyMembership membership = activeMemberships(profile.getId()).stream()
                .filter(m -> m.getPropertyId().equals(meter.getPropertyId()))
                .findFirst()
                .orElseThrow(() -> ApiException.forbidden("Only a tenant of this property can submit this reading."));
        boolean designated = profile.getId().equals(meter.getDesignatedTenantId());
        boolean covers = coveredRooms(meterId).stream().anyMatch(currentRooms(membership.getId())::contains);
        String reason = refusal(meter, designated, covers);
        if (reason != null) {
            throw ApiException.forbidden(reason);
        }
        if (readings.findLatestConfirmed(meterId).isEmpty()) {
            throw ApiException.badRequest("NO_FIRST_READING", "The owner must record this meter's first reading.");
        }
        String today = BsCalendar.today();
        Window w = window(meter.getPropertyId());
        // Batch 30: tenants read the meter in the days before the bill date.
        if (w.notOpenReason() != null) {
            throw ApiException.badRequest("READING_WINDOW_CLOSED", w.notOpenReason());
        }
        if (skipped(meterId, w)) {
            throw ApiException.conflict("READING_SKIPPED", SKIPPED_REASON);
        }
        if (thisMonth(meterId, w.openAfter()).isPresent()) {
            throw ApiException.conflict("READING_ALREADY_SUBMITTED",
                    "This month's reading for this meter has already been submitted.");
        }

        SubmitReadingRequest s = new SubmitReadingRequest();
        s.setReadingType(ReadingType.BILLING_RUN);
        s.setReadingValue(req.getReadingValue());
        s.setReadingDateBs(today);
        s.setSubmissionDateBs(today);
        s.setNotes(req.getNotes());
        // M5 / spec M13: a tenant's reading always comes with a photo of the
        // meter, so the owner can check it before confirming.
        if (req.getPhotoFileId() == null) {
            throw ApiException.badRequest("PHOTO_REQUIRED", "Take a photo of the meter to submit the reading.");
        }
        StoredFile photo = files.findByIdAndDeletedAtIsNull(req.getPhotoFileId())
                .filter(f -> f.getOwnerUserId().equals(user.userId()) && f.getPurpose() == FilePurpose.METER_PHOTO)
                .orElseThrow(() -> ApiException.badRequest("PHOTO_INVALID",
                        "The meter photo must be a meter photo you uploaded."));
        // H5: tie the photo to the meter's property so the owner can open it.
        photo = fileService.attachToProperty(photo, meter.getPropertyId());
        s.setPhotoUrl("/api/v1/files/" + photo.getId() + "/content");
        MeterReadingResponse saved = readingService.submitReading(meterId, s);
        readings.findById(saved.getId()).ifPresent(r -> {
            r.setSubmittedBy(user.userId());
            readings.save(r);
        });
        notifier.toPropertyStaff(meter.getPropertyId(), Notification.Type.READING_SUBMITTED,
                meter.getLabel() + " · " + req.getReadingValue().toPlainString() + " · " + profile.getFullName(),
                "METER", meterId);
        return saved;
    }

    // ── Batch 36: Skip this month (CR-35) ───────────────────────────────────

    static final String SKIPPED_REASON =
            "The owner skipped this month's reading. Its units are counted in next month's reading.";

    /**
     * Owner skips a meter's reading for the period closing now: no reading is
     * expected and nothing is billed from the meter this month; the next
     * reading's units cover both months. Only while no reading of this period
     * has been sent, and only for a meter that has its first reading.
     */
    @Transactional
    public ReadingDueResponse skip(UUID meterId) {
        AuthUser user = guard.requireUser();
        Meter meter = meters.findById(meterId)
                .filter(x -> x.isActive() && x.getStatus() == MeterStatus.ACTIVE)
                .orElseThrow(() -> ApiException.notFound("METER_NOT_FOUND", "Meter not found."));
        Window w = window(meter.getPropertyId());
        if (readings.findLatestConfirmed(meterId).isEmpty()) {
            throw ApiException.badRequest("NO_FIRST_READING", "Record this meter's first reading instead.");
        }
        if (thisMonth(meterId, w.openAfter()).isPresent()) {
            throw ApiException.conflict("READING_ALREADY_SUBMITTED",
                    "This month's reading has already been sent. Confirm or discard it instead.");
        }
        // Batch 38 (CR-60): the reading that closes a Path C move-out cannot be
        // skipped, or the leaver's units would roll onto the stayers' next bill.
        Optional<String> closes = pathCClosing(meter, w);
        if (closes.isPresent()) {
            throw ApiException.conflict("CLOSES_PATH_C_MOVE_OUT", "This reading closes " + closes.get()
                    + "'s move-out, so it cannot be skipped. Enter it, or use Estimate or Proceed without reading"
                    + " on the move-out.");
        }
        if (!skipped(meterId, w)) {
            skips.save(MeterReadingSkip.builder()
                    .meterId(meterId)
                    .propertyId(meter.getPropertyId())
                    .periodCloseBs(w.close())
                    .skippedBy(user.userId())
                    .build());
        }
        return row(meter, w, true, null, false);
    }

    /** Owner takes a skip back (while this period's reading is still missing). */
    @Transactional
    public ReadingDueResponse unskip(UUID meterId) {
        Meter meter = meters.findById(meterId)
                .orElseThrow(() -> ApiException.notFound("METER_NOT_FOUND", "Meter not found."));
        Window w = window(meter.getPropertyId());
        skips.findByMeterIdAndPeriodCloseBs(meterId, w.close()).ifPresent(skips::delete);
        skips.flush();
        return row(meter, w, true, null, false);
    }

    /**
     * Batch 38 (CR-60): the name of a tenant whose Path C move-out this
     * period's reading of the meter closes (their vacate date falls in the
     * period and one of their rooms is on the meter), if any.
     */
    Optional<String> pathCClosing(Meter meter, Window w) {
        if (meter.getMeterType() != MeterType.TENANT_SUPPLY) {
            return Optional.empty();
        }
        int billingDay = properties.findById(meter.getPropertyId()).map(p -> (int) p.getBillingDay()).orElse(1);
        List<MoveOut> pathC = em.createQuery("""
                select mo from MoveOut mo where mo.propertyId = :pid
                  and mo.path = com.renterp.domain.moveout.entity.MoveOut$Path.C
                  and mo.status in (com.renterp.domain.moveout.entity.MoveOut$Status.APPROVED,
                                    com.renterp.domain.moveout.entity.MoveOut$Status.VACATED)
                """, MoveOut.class).setParameter("pid", meter.getPropertyId()).getResultList();
        Set<UUID> meterRooms = null;
        for (MoveOut mo : pathC) {
            if (!BsCalendar.readingWindowOf(mo.getPlannedMoveOutBs(), billingDay)[1].equals(w.close())) {
                continue;
            }
            if (meterRooms == null) {
                meterRooms = coverage.findActiveAsOf(meter.getId(), mo.getPlannedMoveOutBs()).stream()
                        .map(MeterRoomCoverage::getRoomId).collect(Collectors.toSet());
            }
            Set<UUID> rooms = meterRooms;
            boolean onMeter = assignments.findByMembershipIdOrderByEffectiveFromBsAsc(mo.getMembershipId()).stream()
                    .filter(a -> a.getEffectiveFromBs().compareTo(mo.getPlannedMoveOutBs()) <= 0
                            && (a.getEffectiveToBs() == null
                            || a.getEffectiveToBs().compareTo(mo.getPlannedMoveOutBs()) >= 0))
                    .anyMatch(a -> rooms.contains(a.getRoomId()));
            if (onMeter) {
                return Optional.of(memberships.findById(mo.getMembershipId())
                        .flatMap(m -> profiles.findById(m.getTenantProfileId()))
                        .map(TenantProfile::getFullName).orElse("a tenant"));
            }
        }
        return Optional.empty();
    }

    private boolean skipped(UUID meterId, Window w) {
        return skips.existsByMeterIdAndPeriodCloseBs(meterId, w.close());
    }

    // ── Batch 37: Reject a tenant's monthly reading, with a reason ─────────

    /**
     * Owner rejects a reading that waits for confirmation. The reading leaves
     * the chain (so the tenant can send a new one this period) and the reason
     * is kept and shown to the tenant, who is told about it.
     */
    @Transactional
    public ReadingDueResponse reject(UUID readingId, RejectReadingRequest req) {
        AuthUser user = guard.requireUser();
        MeterReading r = readings.findById(readingId)
                .orElseThrow(() -> ApiException.notFound("READING_NOT_FOUND", "Reading not found."));
        if (r.getReadingType() != ReadingType.BILLING_RUN) {
            throw ApiException.badRequest("NOT_A_MONTHLY_READING", "Only a monthly reading can be rejected here.");
        }
        if (r.getStatus() != ReadingStatus.PENDING) {
            throw ApiException.conflict("READING_NOT_PENDING",
                    "Only a reading that waits for confirmation can be rejected. Correct a confirmed one instead.");
        }
        Meter meter = meters.findById(r.getMeterId())
                .orElseThrow(() -> ApiException.notFound("METER_NOT_FOUND", "Meter not found."));
        String reason = req.getReason().trim();
        int billingDay = properties.findById(meter.getPropertyId()).map(p -> (int) p.getBillingDay()).orElse(1);
        String close = BsCalendar.readingWindowOf(r.getReadingDateBs(), billingDay)[1];
        rejections.save(MeterReadingRejection.builder()
                .meterId(meter.getId())
                .propertyId(meter.getPropertyId())
                .periodCloseBs(close)
                .readingValue(r.getReadingValue())
                .readingDateBs(r.getReadingDateBs())
                .photoUrl(r.getPhotoUrl())
                .submittedBy(r.getSubmittedBy())
                .reason(reason)
                .rejectedBy(user.userId())
                .build());
        UUID submitter = r.getSubmittedBy();
        readingService.discardPendingReading(readingId);
        readings.flush();
        if (submitter != null) {
            profiles.findByUserId(submitter).ifPresent(p -> notifier.toProfile(p.getId(), meter.getPropertyId(),
                    Notification.Type.READING_REJECTED,
                    meter.getLabel() + " · " + reason + " · send it again", "METER", meter.getId()));
        }
        Window w = window(meter.getPropertyId());
        return row(meter, w, true, null,
                isVacant(meter, occupiedRooms(meter.getPropertyId()), activeProfiles(meter.getPropertyId())));
    }

    // ── Batch 37: empty meters ─────────────────────────────────────────────

    /**
     * A tenant-read meter that no current tenant can read: none of its rooms
     * has a tenant and its designated tenant (if any) has left. The owner reads
     * it themselves (MTR: readings for vacant rooms), so its units are measured.
     */
    static boolean isVacant(Meter m, Set<UUID> occupiedRooms, Set<UUID> activeProfiles, Set<UUID> meterRooms) {
        if (m.getMeterType() != MeterType.TENANT_SUPPLY
                || m.getReadingResponsibility() == ReadingResponsibility.LANDLORD_ONLY) {
            return false;
        }
        if (m.getReadingResponsibility() == ReadingResponsibility.DESIGNATED_TENANT) {
            return m.getDesignatedTenantId() == null || !activeProfiles.contains(m.getDesignatedTenantId());
        }
        return meterRooms.stream().noneMatch(occupiedRooms::contains);
    }

    private boolean isVacant(Meter m, Set<UUID> occupiedRooms, Set<UUID> activeProfiles) {
        return isVacant(m, occupiedRooms, activeProfiles, coveredRooms(m.getId()));
    }

    /** Rooms with a current tenant at the property. */
    Set<UUID> occupiedRooms(UUID propertyId) {
        Set<UUID> out = new HashSet<>();
        for (TenantPropertyMembership m : memberships.findByPropertyIdAndStatus(propertyId, MembershipStatus.ACTIVE)) {
            out.addAll(currentRooms(m.getId()));
        }
        return out;
    }

    private Set<UUID> activeProfiles(UUID propertyId) {
        return memberships.findByPropertyIdAndStatus(propertyId, MembershipStatus.ACTIVE).stream()
                .map(TenantPropertyMembership::getTenantProfileId).collect(Collectors.toSet());
    }

    // ── Helpers ─────────────────────────────────────────────────────────────

    /**
     * M5: the start of the billing period that is closing now for this
     * property (its billing day decides), instead of the calendar month. A
     * reading dated on or after it counts as "this period's" reading.
     */
    /** Batch 40 (CR-53): the property's bill cycle today. */
    public static Window cycleOf(Property p, String today) {
        return Window.of(today, p.getBillingDay(), openDaysOf(p));
    }

    /** Batch 40 (CR-53): the property's current bill cycle. */
    @Transactional(readOnly = true)
    public com.renterp.domain.meterreading.dto.BillingCycleResponse billingCycle(UUID propertyId) {
        Property p = properties.findById(propertyId)
                .orElseThrow(() -> ApiException.notFound("PROPERTY_NOT_FOUND", "Property not found."));
        Window w = cycleOf(p, BsCalendar.today());
        return new com.renterp.domain.meterreading.dto.BillingCycleResponse(w.opens(), w.close(), w.isOpen(),
                openDaysOf(p), p.getCycleOpenDays() == null || p.getCycleOpenDays() <= 0);
    }

    private Window window(UUID propertyId) {
        Property p = properties.findById(propertyId).orElse(null);
        int billingDay = p == null ? 1 : p.getBillingDay();
        return Window.of(BsCalendar.today(), billingDay, p == null ? DEFAULT_OPEN_DAYS_METERED : openDaysOf(p));
    }

    /** Batch 40 (CR-53): the default cycle start for sub-meters and for everything else. */
    public static final int DEFAULT_OPEN_DAYS_METERED = 3;
    public static final int DEFAULT_OPEN_DAYS_FIXED = 1;

    /**
     * Batch 40 (CR-53): how many days before the bill date the property's bill
     * cycle opens: its own setting, else 3 for sub-meters and 1 otherwise.
     */
    public static int openDaysOf(Property p) {
        Short own = p.getCycleOpenDays();
        if (own != null && own > 0) {
            return own;
        }
        return p.getElectricityBillingMode() == Property.ElectricityBillingMode.SUB_METERED
                ? DEFAULT_OPEN_DAYS_METERED : DEFAULT_OPEN_DAYS_FIXED;
    }

    /**
     * Batch 30: the reading period today is in, {@code (openAfter, close]}. A
     * reading dated in it is "this period's" reading and goes on the bill of the
     * period that closes on {@code close} (the bill date). Tenants may submit from
     * {@code opens} (the cycle start, {@code openDays} before it, CR-53) to it.
     */
    public record Window(String today, String openAfter, String close, String opens) {
        public static Window of(String today, int billingDay, int openDays) {
            String[] w = BsCalendar.readingWindowOf(today, billingDay);
            String opens = BsCalendar.addDays(w[1], -Math.max(0, openDays));
            if (opens.compareTo(w[0]) <= 0) {
                opens = BsCalendar.addDays(w[0], 1);
            }
            return new Window(today, w[0], w[1], opens);
        }

        /** True once the bill cycle has opened (CR-53). */
        public boolean isOpen() {
            return today.compareTo(opens) >= 0;
        }

        /** Null while tenants may submit, else when they can. */
        String notOpenReason() {
            return today.compareTo(opens) >= 0 ? null
                    : "Meter readings open on " + opens + ". Submit by " + close + ".";
        }
    }

    /** Null when the tenant may read the meter, else the reason. */
    private static String refusal(Meter meter, boolean designated, boolean covers) {
        if (meter.getMeterType() != MeterType.TENANT_SUPPLY) {
            return "Only the owner records this meter.";
        }
        return switch (meter.getReadingResponsibility()) {
            case LANDLORD_ONLY -> "Only the owner records this meter.";
            case DESIGNATED_TENANT -> designated ? null : "Another tenant is responsible for this meter.";
            case FIRST_SUBMISSION_WINS -> covers ? null : "This meter does not cover your room.";
        };
    }

    private ReadingDueResponse row(Meter m, Window w, boolean canSubmit, String reason, boolean vacant) {
        Optional<MeterReading> last = readings.findLatestConfirmed(m.getId());
        Optional<MeterReading> now = thisMonth(m.getId(), w.openAfter());
        List<String> roomNames = rooms.findAllById(coveredRooms(m.getId())).stream()
                .map(Room::getName).sorted().toList();
        boolean byTenant = now.map(r -> r.getSubmittedBy() != null
                && profiles.findByUserId(r.getSubmittedBy()).isPresent()).orElse(false);
        boolean open = now.isEmpty();
        boolean skippedNow = open && skipped(m.getId(), w);
        // Batch 37: while nothing is waiting, the latest rejection of this period.
        Optional<MeterReadingRejection> rejected = open && !skippedNow
                ? rejections.findFirstByMeterIdAndPeriodCloseBsOrderByCreatedAtDesc(m.getId(), w.close())
                : Optional.empty();
        return new ReadingDueResponse(m.getId(), m.getPropertyId(), m.getLabel(), m.getSerialNumber(),
                m.getMeterType().name(), m.getMeterPurpose().name(), m.getReadingResponsibility().name(), roomNames,
                last.map(MeterReading::getReadingValue).orElse(null),
                last.map(MeterReading::getReadingDateBs).orElse(null),
                now.map(r -> r.getStatus().name()).orElse(skippedNow ? "SKIPPED" : "NONE"),
                now.map(MeterReading::getId).orElse(null),
                now.map(MeterReading::getReadingValue).orElse(null),
                now.map(MeterReading::getPhotoUrl).orElse(null),
                byTenant,
                canSubmit && open && !skippedNow,
                !canSubmit ? reason : (skippedNow ? SKIPPED_REASON
                        : open ? null : "This month's reading has already been submitted."),
                w.opens(), w.close(),
                rejected.map(MeterReadingRejection::getReason).orElse(null),
                rejected.map(MeterReadingRejection::getReadingValue).orElse(null),
                vacant,
                pathCClosing(m, w).orElse(null),
                monthlyTasks == null ? null
                        : monthlyTasks.taskOf(m.getId(), w.close()).map(t -> t.getStatus().name()).orElse(null),
                now.filter(r -> r.getStatus() == ReadingStatus.PENDING)
                        .flatMap(readingService::olderWaiting).map(MeterReading::getReadingDateBs).orElse(null));
    }

    /** The meter's BILLING_RUN reading (pending or confirmed) of this reading period, if any. */
    private Optional<MeterReading> thisMonth(UUID meterId, String openAfter) {
        return em.createQuery("""
                select r from MeterReading r
                where r.meterId = :meter and r.readingType = :type and r.readingDateBs > :since
                  and r.status in (:statuses)
                order by r.readingDateBs desc
                """, MeterReading.class)
                .setParameter("meter", meterId)
                .setParameter("type", ReadingType.BILLING_RUN)
                .setParameter("since", openAfter)
                .setParameter("statuses", List.of(ReadingStatus.PENDING, ReadingStatus.CONFIRMED))
                .setMaxResults(1)
                .getResultStream().findFirst();
    }

    private List<Meter> activeMeters(UUID propertyId) {
        return em.createQuery("""
                select m from Meter m where m.propertyId = :pid and m.active = true and m.status = :active
                order by m.label
                """, Meter.class)
                .setParameter("pid", propertyId)
                .setParameter("active", MeterStatus.ACTIVE)
                .getResultList();
    }

    private Set<UUID> coveredRooms(UUID meterId) {
        return coverage.findActiveAsOf(meterId, BsCalendar.today()).stream()
                .map(MeterRoomCoverage::getRoomId).collect(Collectors.toSet());
    }

    private List<TenantPropertyMembership> activeMemberships(UUID profileId) {
        return memberships.findByTenantProfileId(profileId, Pageable.unpaged()).getContent().stream()
                .filter(m -> m.getStatus() == MembershipStatus.ACTIVE).toList();
    }

    private Set<UUID> currentRooms(UUID membershipId) {
        return assignments.findByMembershipIdAndEffectiveToBsIsNull(membershipId).stream()
                .map(RoomAssignment::getRoomId).collect(Collectors.toSet());
    }
}
