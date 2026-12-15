package com.renterp.domain.meterreading.service;

import com.renterp.common.exception.ApiException;
import com.renterp.common.util.BsCalendar;
import com.renterp.domain.auth.security.AccessGuard;
import com.renterp.domain.auth.security.AuthUser;
import com.renterp.domain.auth.security.ResourceAccess;
import com.renterp.domain.file.entity.StoredFile;
import com.renterp.domain.file.entity.StoredFile.FilePurpose;
import com.renterp.domain.file.repository.StoredFileRepository;
import com.renterp.domain.file.service.FileService;
import com.renterp.domain.meter.entity.Meter;
import com.renterp.domain.meter.entity.Meter.MeterStatus;
import com.renterp.domain.meter.entity.Meter.MeterType;
import com.renterp.domain.meter.entity.MeterRoomCoverage;
import com.renterp.domain.meter.repository.MeterRepository;
import com.renterp.domain.meter.repository.MeterRoomCoverageRepository;
import com.renterp.domain.meterreading.dto.MeterReadingResponse;
import com.renterp.domain.meterreading.dto.ReadingTaskResponse;
import com.renterp.domain.meterreading.dto.SubmitReadingRequest;
import com.renterp.domain.meterreading.dto.TenantReadingRequest;
import com.renterp.domain.meterreading.entity.MeterReading;
import com.renterp.domain.meterreading.entity.MeterReading.ReadingStatus;
import com.renterp.domain.meterreading.entity.MeterReading.ReadingType;
import com.renterp.domain.meterreading.entity.ReadingTask;
import com.renterp.domain.meterreading.entity.ReadingTask.Status;
import com.renterp.domain.meterreading.repository.MeterReadingRepository;
import com.renterp.domain.meterreading.repository.MeterReadingSkipRepository;
import com.renterp.domain.meterreading.repository.ReadingTaskRepository;
import com.renterp.domain.notification.entity.Notification;
import com.renterp.domain.notification.service.NotificationService;
import com.renterp.domain.property.entity.Property;
import com.renterp.domain.property.repository.PropertyRepository;
import com.renterp.domain.structure.entity.Room;
import com.renterp.domain.structure.repository.RoomRepository;
import com.renterp.domain.tenancy.entity.TenantProfile;
import com.renterp.domain.tenancy.entity.TenantPropertyMembership;
import com.renterp.domain.tenancy.entity.TenantPropertyMembership.MembershipStatus;
import com.renterp.domain.tenancy.repository.TenantProfileRepository;
import com.renterp.domain.tenancy.repository.TenantPropertyMembershipRepository;
import jakarta.persistence.EntityManager;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Batch 36: "Update skipped meter reading" (CR-51, CR-59, CR-62, MTR-079).
 *
 * <p>There is no general move-in reading: a newcomer starts from the meter's
 * latest reading. Only a meter whose last monthly reading the owner skipped
 * gets a task when someone moves in onto it, because the next reading would
 * otherwise mix the skipped month's units into the newcomer's share. The task
 * shows on the owner's and the newcomer's Home:
 * <ul>
 *   <li>the tenant sends the reading with a photo (LOCKED until the owner
 *       approves or rejects it; a rejection reopens the task);</li>
 *   <li>or the owner enters it (no approval);</li>
 *   <li>untouched when the meter's next monthly reading opens, it EXPIRES and
 *       that month is billed from the old reading (MTR-079 / CR-58);</li>
 *   <li>a second newcomer on the same meter REPLACES an untouched task; the
 *       newer reading serves both, shared by days (CR-62).</li>
 * </ul>
 * The reading is a TENANT_JOIN reading, which billing already treats as the
 * newcomer's start point.
 *
 * <p>Batch 38 adds the move-out closing reading ({@link ReadingTask.Kind#MOVE_OUT_CLOSING},
 * CR-54): for a Path A/B move-out, one task per meter on the leaver's rooms
 * opens N days before the vacate date (the property's move-day days). The
 * leaver sends it with a photo (owner approves or rejects) or the owner
 * enters it. Two settlements on one meter and date share one task (MR-008).
 * The reading is a VACANCY reading; the settlement uses it to cut the meter.
 * Untouched when the meter's next monthly reading opens, it expires and the
 * owner closes the meter with an estimate or without a reading.
 */
@Slf4j
@Service
public class ReadingTaskService {

    private final ReadingTaskRepository tasks;
    private final MeterReadingSkipRepository skips;
    private final MeterReadingRepository readings;
    private final MeterReadingService readingService;
    private final MeterRepository meters;
    private final MeterRoomCoverageRepository coverage;
    private final PropertyRepository properties;
    private final TenantPropertyMembershipRepository memberships;
    private final TenantProfileRepository profiles;
    private final RoomRepository rooms;
    private final StoredFileRepository files;
    private final FileService fileService;
    private final AccessGuard guard;
    private final ResourceAccess access;
    private final NotificationService notifier;
    private final EntityManager em;

    public ReadingTaskService(ReadingTaskRepository tasks, MeterReadingSkipRepository skips,
                              MeterReadingRepository readings, MeterReadingService readingService,
                              MeterRepository meters, MeterRoomCoverageRepository coverage,
                              PropertyRepository properties, TenantPropertyMembershipRepository memberships,
                              TenantProfileRepository profiles, RoomRepository rooms, StoredFileRepository files,
                              FileService fileService, AccessGuard guard, ResourceAccess access,
                              NotificationService notifier, EntityManager em) {
        this.tasks = tasks;
        this.skips = skips;
        this.readings = readings;
        this.readingService = readingService;
        this.meters = meters;
        this.coverage = coverage;
        this.properties = properties;
        this.memberships = memberships;
        this.profiles = profiles;
        this.rooms = rooms;
        this.files = files;
        this.fileService = fileService;
        this.guard = guard;
        this.access = access;
        this.notifier = notifier;
        this.em = em;
    }

    // ── Opening ──────────────────────────────────────────────────────────────

    /**
     * A tenancy has started (Add Tenant): one task for each of the newcomer's
     * meters whose last monthly reading was skipped and that has not been read
     * since. Runs inside the Add Tenant transaction.
     */
    @Transactional
    public List<ReadingTask> openForMoveIn(UUID propertyId, UUID membershipId, Collection<UUID> roomIds,
                                           String moveInBs) {
        Property p = properties.findById(propertyId).orElse(null);
        if (p == null || roomIds == null || roomIds.isEmpty()) {
            return List.of();
        }
        int billingDay = p.getBillingDay();
        String expires = expiresFor(moveInBs, billingDay, ReadingDueService.openDaysOf(p));
        if (BsCalendar.today().compareTo(expires) >= 0) {
            return List.of();   // back-dated so far that the next monthly reading is already open
        }
        // The monthly period before the one the move-in falls in closed on lastClose.
        String lastClose = BsCalendar.readingWindowOf(moveInBs, billingDay)[0];
        List<ReadingTask> opened = new ArrayList<>();
        for (Meter meter : tenantMeters(propertyId)) {
            boolean covers = coverage.findActiveAsOf(meter.getId(), moveInBs).stream()
                    .map(MeterRoomCoverage::getRoomId).anyMatch(roomIds::contains);
            if (!covers || !needsTask(meter.getId(), lastClose, moveInBs)) {
                continue;
            }
            Optional<ReadingTask> live = tasks.findFirstByMeterIdAndKindAndStatusIn(meter.getId(),
                    ReadingTask.Kind.MOVE_IN_SKIPPED, ReadingTask.LIVE);
            if (live.isPresent() && live.get().getStatus() == Status.LOCKED) {
                continue;   // a submitted reading is waiting; it serves this newcomer too (day split)
            }
            live.ifPresent(old -> {
                old.setStatus(Status.REPLACED);
                old.setClosedAt(Instant.now());
                tasks.saveAndFlush(old);
            });
            ReadingTask t = tasks.saveAndFlush(ReadingTask.builder()
                    .propertyId(propertyId)
                    .meterId(meter.getId())
                    .membershipId(membershipId)
                    .kind(ReadingTask.Kind.MOVE_IN_SKIPPED)
                    .moveInBs(moveInBs)
                    .expiresOnBs(expires)
                    .build());
            live.ifPresent(old -> {
                old.setReplacedBy(t.getId());
                tasks.save(old);
            });
            opened.add(t);
            log.info("Skipped-meter task opened - meter: {}, membership: {}, move-in: {}, replaced: {}",
                    meter.getId(), membershipId, moveInBs, live.map(ReadingTask::getId).orElse(null));
            notifier.toTenant(membershipId, Notification.Type.READING_DUE,
                    "Update skipped meter reading · " + meter.getLabel(), "READING_TASK", t.getId());
            notifier.toPropertyStaff(propertyId, Notification.Type.READING_DUE,
                    "Update skipped meter reading · " + meter.getLabel(), "READING_TASK", t.getId());
        }
        return opened;
    }

    /**
     * CR-51 / CR-59: a task only when the owner skipped the meter's last
     * monthly reading and no reading of any kind was confirmed since.
     */
    boolean needsTask(UUID meterId, String lastClose, String moveInBs) {
        if (!skips.existsByMeterIdAndPeriodCloseBs(meterId, lastClose)) {
            return false;
        }
        List<MeterReading> latest = readings.findLatestConfirmedOnOrBefore(meterId, moveInBs, PageRequest.of(0, 1));
        return latest.isEmpty() || latest.get(0).getReadingDateBs().compareTo(lastClose) <= 0;
    }

    /**
     * The day the meter's next monthly reading opens, after the move-in: an
     * untouched task expires then (MTR-079).
     */
    static String expiresFor(String moveInBs, int billingDay, int openDays) {
        ReadingDueService.Window w = ReadingDueService.Window.of(moveInBs, billingDay, openDays);
        if (w.opens().compareTo(moveInBs) > 0) {
            return w.opens();
        }
        return ReadingDueService.Window.of(BsCalendar.addDays(w.close(), 1), billingDay, openDays).opens();
    }

    // ── Batch 38: move-out closing reading (CR-54, MR-008) ──────────────────

    /**
     * Opens the closing reading task of one meter for a vacate date, unless a
     * live one already exists for that meter and date (shared, MR-008) or one
     * was already done. Returns the task (new or shared), or empty when the
     * reading for that date was already taken.
     */
    @Transactional
    public Optional<ReadingTask> openClosing(UUID propertyId, UUID meterId, UUID membershipId, String vacateBs) {
        return openMoveDay(propertyId, meterId, membershipId, vacateBs, ReadingTask.Kind.MOVE_OUT_CLOSING);
    }

    /**
     * Batch 39: opens a move-day reading task (a move-out's closing reading or
     * a room change's reading, CR-54) of one meter and date. A live task of
     * either kind on the same meter and date is shared (MR-008); a done or
     * expired one means the reading for that date was already dealt with.
     */
    @Transactional
    public Optional<ReadingTask> openMoveDay(UUID propertyId, UUID meterId, UUID membershipId, String vacateBs,
                                             ReadingTask.Kind kind) {
        Optional<ReadingTask> live = tasks.findFirstByMeterIdAndKindInAndMoveInBsAndStatusIn(meterId,
                ReadingTask.MOVE_DAY, vacateBs, ReadingTask.LIVE);
        if (live.isPresent()) {
            return live;
        }
        if (tasks.findFirstByMeterIdAndKindInAndMoveInBsAndStatusIn(meterId, ReadingTask.MOVE_DAY,
                vacateBs, java.util.EnumSet.of(Status.DONE, Status.EXPIRED)).isPresent()) {
            return Optional.empty();
        }
        Property p = properties.findById(propertyId).orElse(null);
        Meter meter = meters.findById(meterId).orElse(null);
        if (p == null || meter == null) {
            return Optional.empty();
        }
        String expires = expiresFor(vacateBs, p.getBillingDay(), ReadingDueService.openDaysOf(p));
        ReadingTask t = tasks.saveAndFlush(ReadingTask.builder()
                .propertyId(propertyId)
                .meterId(meterId)
                .membershipId(membershipId)
                .kind(kind)
                .moveInBs(vacateBs)
                .expiresOnBs(expires)
                .build());
        log.info("Move-day reading task opened - kind: {}, meter: {}, membership: {}, date: {}", kind, meterId,
                membershipId, vacateBs);
        String title = (kind == ReadingTask.Kind.ROOM_CHANGE ? "Room change meter reading · "
                : "Closing meter reading · ") + meter.getLabel() + " · " + vacateBs;
        notifier.toTenant(membershipId, Notification.Type.READING_DUE, title, "READING_TASK", t.getId());
        notifier.toPropertyStaff(propertyId, Notification.Type.READING_DUE, title, "READING_TASK", t.getId());
        return Optional.of(t);
    }

    /** The move-out was cancelled or replaced: its untouched closing task closes (REPLACED). */
    @Transactional
    public void closeClosing(UUID meterId, String vacateBs) {
        tasks.findFirstByMeterIdAndKindInAndMoveInBsAndStatusIn(meterId, ReadingTask.MOVE_DAY, vacateBs,
                ReadingTask.LIVE).ifPresent(t -> {
            // Batch 39 (MR-008): a room change on the same meter and date still needs it.
            if (usedByRoomChange(t.getId())) {
                return;
            }
            if (t.getReadingId() != null) {
                readings.findById(t.getReadingId())
                        .filter(r -> r.getStatus() == ReadingStatus.PENDING)
                        .ifPresent(r -> readingService.discardPendingReading(r.getId()));
                t.setReadingId(null);
            }
            t.setStatus(Status.REPLACED);
            t.setClosedAt(Instant.now());
            tasks.save(t);
            log.info("Closing reading task closed - task: {}", t.getId());
        });
    }

    // ── Lists ────────────────────────────────────────────────────────────────

    /** Owner: the property's live tasks. */
    @Transactional
    public List<ReadingTaskResponse> forProperty(UUID propertyId) {
        expireDue(BsCalendar.today());
        return tasks.findByPropertyIdAndStatusInOrderByCreatedAtAsc(propertyId, ReadingTask.LIVE).stream()
                .filter(t -> t.getKind() != ReadingTask.Kind.MONTHLY)   // batch 40: on the Readings screen
                .map(this::refresh).filter(t -> ReadingTask.LIVE.contains(t.getStatus()))
                .map(this::response).toList();
    }

    /** Tenant: live tasks of their own tenancies. */
    @Transactional
    public List<ReadingTaskResponse> mine() {
        AuthUser user = guard.requireUser();
        Optional<TenantProfile> profile = profiles.findByUserId(user.userId());
        if (profile.isEmpty()) {
            return List.of();
        }
        List<UUID> mids = memberships.findByTenantProfileId(profile.get().getId(), Pageable.unpaged()).getContent()
                .stream().filter(m -> m.getStatus() == MembershipStatus.ACTIVE)
                .map(TenantPropertyMembership::getId).toList();
        if (mids.isEmpty()) {
            return List.of();
        }
        expireDue(BsCalendar.today());
        java.util.LinkedHashMap<UUID, ReadingTask> found = new java.util.LinkedHashMap<>();
        for (ReadingTask t : tasks.findByMembershipIdInAndStatusInOrderByCreatedAtAsc(mids, ReadingTask.LIVE)) {
            if (t.getKind() == ReadingTask.Kind.MONTHLY) {
                continue;
            }
            found.put(t.getId(), t);
        }
        // Batch 38 (MR-008): a closing task opened for another leaver on the
        // same meter and date is this leaver's too.
        for (UUID mid : mids) {
            for (ReadingTask t : sharedClosingTasks(mid)) {
                found.putIfAbsent(t.getId(), t);
            }
        }
        // Batch 39: the move-day tasks of this tenant's room changes (one may be
        // a leaver's closing task on the same meter and date, MR-008).
        for (ReadingTask t : em.createQuery("""
                select t from ReadingTask t, RoomChangeMeter c, RoomChange rc
                where c.taskId = t.id and rc.id = c.roomChangeId and rc.membershipId in :mids
                  and t.status in :live
                """, ReadingTask.class).setParameter("mids", mids).setParameter("live", ReadingTask.LIVE)
                .getResultList()) {
            found.putIfAbsent(t.getId(), t);
        }
        return found.values().stream()
                .map(this::refresh).filter(t -> ReadingTask.LIVE.contains(t.getStatus()))
                .map(this::response).toList();
    }

    /** Live closing tasks on this tenancy's meters for its approved vacate date. */
    private List<ReadingTask> sharedClosingTasks(UUID membershipId) {
        List<String> dates = em.createQuery("""
                select mo.plannedMoveOutBs from MoveOut mo where mo.membershipId = :mid
                  and mo.status = com.renterp.domain.moveout.entity.MoveOut$Status.APPROVED
                """, String.class).setParameter("mid", membershipId).getResultList();
        if (dates.isEmpty()) {
            return List.of();
        }
        TenantPropertyMembership m = memberships.findById(membershipId).orElse(null);
        if (m == null) {
            return List.of();
        }
        Set<UUID> rooms = currentRoomIds(membershipId);
        List<ReadingTask> out = new ArrayList<>();
        for (ReadingTask t : tasks.findByPropertyIdAndKindInAndMoveInBsAndStatusIn(m.getPropertyId(),
                ReadingTask.MOVE_DAY, dates.get(0), ReadingTask.LIVE)) {
            boolean covers = coverage.findActiveAsOf(t.getMeterId(), BsCalendar.today()).stream()
                    .map(MeterRoomCoverage::getRoomId).anyMatch(rooms::contains);
            if (covers) {
                out.add(t);
            }
        }
        return out;
    }

    private Set<UUID> currentRoomIds(UUID membershipId) {
        return em.createQuery("""
                select a.roomId from RoomAssignment a where a.membershipId = :mid and a.effectiveToBs is null
                """, UUID.class).setParameter("mid", membershipId).getResultStream().collect(Collectors.toSet());
    }

    // ── Doing the task ───────────────────────────────────────────────────────

    /**
     * The newcomer sends the reading with a photo (waits for the owner), or
     * the owner enters it (done at once).
     */
    @Transactional
    public ReadingTaskResponse submit(UUID taskId, TenantReadingRequest req) {
        AuthUser user = guard.requireUser();
        ReadingTask t = lockLive(taskId);
        if (t.getStatus() != Status.OPEN) {
            throw ApiException.conflict("TASK_NOT_OPEN", "This reading has already been sent.");
        }
        String today = BsCalendar.today();
        boolean closing = ReadingTask.MOVE_DAY.contains(t.getKind());
        if (!closing && today.compareTo(t.getMoveInBs()) < 0) {
            throw ApiException.badRequest("BEFORE_MOVE_IN", "This reading can be entered from the move-in date, "
                    + t.getMoveInBs() + ".");
        }
        Meter meter = meters.findById(t.getMeterId())
                .filter(m -> m.isActive() && m.getStatus() == MeterStatus.ACTIVE)
                .orElseThrow(() -> ApiException.conflict("METER_INACTIVE", "This meter is no longer in use."));
        boolean byTenant = closing ? isLeaver(t, user) || isNewcomer(t, user) || isRoomChanger(t, user)
                : isNewcomer(t, user);
        if (!byTenant) {
            access.meter(t.getMeterId(), ResourceAccess.Level.WRITE);
        }

        SubmitReadingRequest s = new SubmitReadingRequest();
        s.setReadingType(closing ? ReadingType.VACANCY : ReadingType.TENANT_JOIN);
        s.setReadingValue(req.getReadingValue());
        s.setReadingDateBs(today);
        s.setSubmissionDateBs(today);
        s.setNotes(req.getNotes());
        if (byTenant) {
            // As with the monthly reading, a tenant's reading comes with a photo.
            if (req.getPhotoFileId() == null) {
                throw ApiException.badRequest("PHOTO_REQUIRED", "Take a photo of the meter to submit the reading.");
            }
            StoredFile photo = files.findByIdAndDeletedAtIsNull(req.getPhotoFileId())
                    .filter(f -> f.getOwnerUserId().equals(user.userId()) && f.getPurpose() == FilePurpose.METER_PHOTO)
                    .orElseThrow(() -> ApiException.badRequest("PHOTO_INVALID",
                            "The meter photo must be a meter photo you uploaded."));
            photo = fileService.attachToProperty(photo, meter.getPropertyId());
            s.setPhotoUrl("/api/v1/files/" + photo.getId() + "/content");
        }
        MeterReadingResponse saved = closing ? readingService.submitClosingReading(t.getMeterId(), s)
                : readingService.submitReading(t.getMeterId(), s);
        t.setReadingId(saved.getId());
        t.setRejectReason(null);
        if (byTenant) {
            readings.findById(saved.getId()).ifPresent(r -> {
                r.setSubmittedBy(user.userId());
                readings.save(r);
            });
            t.setStatus(Status.LOCKED);
            notifier.toPropertyStaff(t.getPropertyId(), Notification.Type.READING_SUBMITTED,
                    meter.getLabel() + " · " + req.getReadingValue().toPlainString() + " · " + tenantName(t),
                    "READING_TASK", t.getId());
        } else {
            readingService.confirmReading(saved.getId());
            t.setStatus(Status.DONE);
            t.setClosedAt(Instant.now());
        }
        log.info("Task reading - kind: {}, task: {}, by tenant: {}, value: {}", t.getKind(), t.getId(), byTenant,
                req.getReadingValue());
        return response(tasks.save(t));
    }

    /** Owner approves the tenant's reading: the task is done. */
    @Transactional
    public ReadingTaskResponse approve(UUID taskId) {
        ReadingTask t = lockLive(taskId);
        access.meter(t.getMeterId(), ResourceAccess.Level.WRITE);
        if (t.getStatus() != Status.LOCKED || t.getReadingId() == null) {
            throw ApiException.conflict("TASK_NOT_WAITING", "There is no reading waiting for approval.");
        }
        readingService.confirmReading(t.getReadingId());
        t.setStatus(Status.DONE);
        t.setClosedAt(Instant.now());
        log.info("Skipped-meter reading approved - task: {}", t.getId());
        return response(tasks.save(t));
    }

    /** Owner rejects the tenant's reading: the task opens again for a new one (CR-42). */
    @Transactional
    public ReadingTaskResponse reject(UUID taskId) {
        return reject(taskId, null);
    }

    /** Batch 37: with the owner's reason, kept on the task and sent to the tenant. */
    @Transactional
    public ReadingTaskResponse reject(UUID taskId, String reason) {
        String why = reason == null || reason.isBlank() ? null
                : reason.trim().substring(0, Math.min(300, reason.trim().length()));
        ReadingTask t = lockLive(taskId);
        access.meter(t.getMeterId(), ResourceAccess.Level.WRITE);
        if (t.getStatus() != Status.LOCKED || t.getReadingId() == null) {
            throw ApiException.conflict("TASK_NOT_WAITING", "There is no reading waiting for approval.");
        }
        readingService.discardPendingReading(t.getReadingId());
        t.setReadingId(null);
        t.setRejectReason(why);
        t.setStatus(BsCalendar.today().compareTo(t.getExpiresOnBs()) >= 0 ? Status.EXPIRED : Status.OPEN);
        if (t.getStatus() == Status.EXPIRED) {
            t.setClosedAt(Instant.now());
        }
        notifier.toTenant(t.getMembershipId(), Notification.Type.READING_REJECTED,
                why == null ? "Meter reading rejected · send it again" : why + " · send it again",
                "READING_TASK", t.getId());
        log.info("Skipped-meter reading rejected - task: {}, now: {}", t.getId(), t.getStatus());
        return response(tasks.save(t));
    }

    // ── Expiry ───────────────────────────────────────────────────────────────

    /** Every morning: untouched tasks whose meter's next monthly reading opened expire (MTR-079). */
    @Scheduled(cron = "${app.readings.task-expiry-cron:0 20 9 * * *}", zone = "Asia/Kathmandu")
    @Transactional
    public void expireJob() {
        int n = expireDue(BsCalendar.today());
        if (n > 0) {
            log.info("Skipped-meter tasks expired: {}", n);
        }
    }

    @Transactional
    public int expireDue(String today) {
        List<ReadingTask> due = tasks.findOpenDue(today);
        for (ReadingTask t : due) {
            t.setStatus(Status.EXPIRED);
            t.setClosedAt(Instant.now());
        }
        tasks.saveAll(due);
        return due.size();
    }

    // ── Helpers ──────────────────────────────────────────────────────────────

    /**
     * A LOCKED task whose reading was confirmed or discarded elsewhere (the
     * reading screens) follows it: confirmed → DONE, gone → OPEN (or EXPIRED).
     */
    private ReadingTask refresh(ReadingTask t) {
        if (t.getStatus() != Status.LOCKED || t.getReadingId() == null) {
            return t;
        }
        Optional<MeterReading> r = readings.findById(t.getReadingId());
        if (r.isPresent() && r.get().getStatus() == ReadingStatus.PENDING) {
            return t;
        }
        if (r.isPresent()) {
            t.setStatus(Status.DONE);
            t.setClosedAt(Instant.now());
        } else {
            t.setReadingId(null);
            boolean late = BsCalendar.today().compareTo(t.getExpiresOnBs()) >= 0;
            t.setStatus(late ? Status.EXPIRED : Status.OPEN);
            if (late) {
                t.setClosedAt(Instant.now());
            }
        }
        return tasks.save(t);
    }

    private ReadingTask lockLive(UUID taskId) {
        ReadingTask t = tasks.findByIdForUpdate(taskId)
                .orElseThrow(() -> ApiException.notFound("TASK_NOT_FOUND", "Reading task not found."));
        // Batch 40: a monthly task follows the monthly reading screens; it is not sent or approved here.
        if (t.getKind() == ReadingTask.Kind.MONTHLY) {
            throw ApiException.conflict("MONTHLY_TASK", "Send or approve this month's reading from the Readings screen.");
        }
        refresh(t);
        if (t.getStatus() == Status.OPEN && BsCalendar.today().compareTo(t.getExpiresOnBs()) >= 0) {
            t.setStatus(Status.EXPIRED);
            t.setClosedAt(Instant.now());
            tasks.save(t);
        }
        if (!ReadingTask.LIVE.contains(t.getStatus())) {
            throw ApiException.conflict("TASK_CLOSED", switch (t.getStatus()) {
                case EXPIRED -> "This reading task has expired: the meter's monthly reading has opened.";
                case REPLACED -> "A newer reading task on this meter replaced this one.";
                default -> "This reading task is already done.";
            });
        }
        return t;
    }

    /**
     * Batch 38: the caller is a leaver of this closing task: one of their
     * tenancies has an approved move-out on the task's date, with a room on
     * the task's meter (MR-008: one task can serve two leavers).
     */
    private boolean isLeaver(ReadingTask t, AuthUser user) {
        Optional<TenantProfile> profile = profiles.findByUserId(user.userId());
        if (profile.isEmpty()) {
            return false;
        }
        List<UUID> mids = em.createQuery("""
                select mo.membershipId from MoveOut mo, TenantPropertyMembership m
                where m.id = mo.membershipId and m.tenantProfileId = :pid and mo.propertyId = :prop
                  and mo.plannedMoveOutBs = :date
                  and mo.status in (com.renterp.domain.moveout.entity.MoveOut$Status.APPROVED,
                                    com.renterp.domain.moveout.entity.MoveOut$Status.VACATED)
                """, UUID.class)
                .setParameter("pid", profile.get().getId())
                .setParameter("prop", t.getPropertyId())
                .setParameter("date", t.getMoveInBs())
                .getResultList();
        if (mids.isEmpty()) {
            return false;
        }
        Set<UUID> meterRooms = coverage.findActiveAsOf(t.getMeterId(), t.getMoveInBs()).stream()
                .map(MeterRoomCoverage::getRoomId).collect(Collectors.toSet());
        for (UUID mid : mids) {
            List<UUID> rooms = em.createQuery("""
                    select a.roomId from RoomAssignment a where a.membershipId = :mid
                      and a.effectiveFromBs <= :date and (a.effectiveToBs is null or a.effectiveToBs >= :date)
                    """, UUID.class).setParameter("mid", mid).setParameter("date", t.getMoveInBs()).getResultList();
            if (rooms.stream().anyMatch(meterRooms::contains)) {
                return true;
            }
        }
        return false;
    }

    /** Batch 39: the caller's room change uses this task. */
    private boolean isRoomChanger(ReadingTask t, AuthUser user) {
        Optional<TenantProfile> profile = profiles.findByUserId(user.userId());
        return profile.isPresent() && em.createQuery("""
                select count(c) from RoomChangeMeter c, RoomChange rc, TenantPropertyMembership m
                where c.taskId = :task and rc.id = c.roomChangeId and m.id = rc.membershipId
                  and m.tenantProfileId = :pid
                """, Long.class).setParameter("task", t.getId()).setParameter("pid", profile.get().getId())
                .getSingleResult() > 0;
    }

    private boolean usedByRoomChange(UUID taskId) {
        return em.createQuery("select count(c) from RoomChangeMeter c where c.taskId = :task", Long.class)
                .setParameter("task", taskId).getSingleResult() > 0;
    }

    /** The task's newcomer is the caller. */
    private boolean isNewcomer(ReadingTask t, AuthUser user) {
        if (t.getMembershipId() == null) {
            return false;
        }
        return memberships.findById(t.getMembershipId())
                .flatMap(m -> profiles.findById(m.getTenantProfileId()))
                .map(p -> user.userId().equals(p.getUserId()))
                .orElse(false);
    }

    private String tenantName(ReadingTask t) {
        if (t.getMembershipId() == null) {
            return "";
        }
        return memberships.findById(t.getMembershipId())
                .flatMap(m -> profiles.findById(m.getTenantProfileId()))
                .map(TenantProfile::getFullName).orElse("");
    }

    private List<Meter> tenantMeters(UUID propertyId) {
        return em.createQuery("""
                select m from Meter m where m.propertyId = :pid and m.active = true and m.status = :active
                  and m.meterType = :type order by m.label
                """, Meter.class)
                .setParameter("pid", propertyId)
                .setParameter("active", MeterStatus.ACTIVE)
                .setParameter("type", MeterType.TENANT_SUPPLY)
                .getResultList();
    }

    private ReadingTaskResponse response(ReadingTask t) {
        Optional<Meter> meter = meters.findById(t.getMeterId());
        Set<UUID> roomIds = coverage.findActiveAsOf(t.getMeterId(), BsCalendar.today()).stream()
                .map(MeterRoomCoverage::getRoomId).collect(Collectors.toSet());
        List<String> roomNames = rooms.findAllById(roomIds).stream().map(Room::getName).sorted().toList();
        List<MeterReading> last = readings.findLatestConfirmedOnOrBefore(t.getMeterId(), BsCalendar.today(),
                PageRequest.of(0, 1));
        Optional<MeterReading> pending = t.getReadingId() == null ? Optional.empty()
                : readings.findById(t.getReadingId());
        return new ReadingTaskResponse(t.getId(), t.getKind().name(), t.getStatus().name(), t.getPropertyId(),
                properties.findById(t.getPropertyId()).map(Property::getName).orElse(""),
                t.getMeterId(), meter.map(Meter::getLabel).orElse(""), roomNames,
                t.getMembershipId(), tenantName(t), t.getMoveInBs(), t.getExpiresOnBs(),
                last.isEmpty() ? null : last.get(0).getReadingValue(),
                last.isEmpty() ? null : last.get(0).getReadingDateBs(),
                t.getReadingId(), pending.map(MeterReading::getReadingValue).orElse(null),
                pending.map(MeterReading::getPhotoUrl).orElse(null),
                t.getRejectReason());
    }
}
