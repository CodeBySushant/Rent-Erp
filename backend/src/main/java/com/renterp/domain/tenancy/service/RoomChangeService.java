package com.renterp.domain.tenancy.service;

import com.renterp.common.exception.ApiException;
import com.renterp.common.util.BsCalendar;
import com.renterp.domain.auth.security.AccessGuard;
import com.renterp.domain.billing.entity.BillingRun;
import com.renterp.domain.billing.entity.TenantBill;
import com.renterp.domain.billing.entity.TenantBillAdjustment;
import com.renterp.domain.billing.repository.BillingRunRepository;
import com.renterp.domain.billing.repository.TenantBillAdjustmentRepository;
import com.renterp.domain.billing.repository.TenantBillRepository;
import com.renterp.domain.meter.entity.Meter;
import com.renterp.domain.meter.entity.MeterRoomCoverage;
import com.renterp.domain.meter.repository.MeterRepository;
import com.renterp.domain.meter.repository.MeterRoomCoverageRepository;
import com.renterp.domain.meterreading.entity.MeterReading;
import com.renterp.domain.meterreading.entity.ReadingTask;
import com.renterp.domain.meterreading.repository.MeterReadingRepository;
import com.renterp.domain.meterreading.repository.ReadingTaskRepository;
import com.renterp.domain.meterreading.service.ReadingTaskService;
import com.renterp.domain.notification.entity.Notification;
import com.renterp.domain.notification.service.NotificationService;
import com.renterp.domain.property.entity.Property;
import com.renterp.domain.property.repository.PropertyRepository;
import com.renterp.domain.structure.entity.Floor;
import com.renterp.domain.structure.entity.Room;
import com.renterp.domain.structure.repository.FloorRepository;
import com.renterp.domain.structure.repository.RoomRepository;
import com.renterp.domain.tenancy.dto.CreateRoomAssignmentRequest;
import com.renterp.domain.tenancy.dto.RoomAssignmentResponse;
import com.renterp.domain.tenancy.dto.RoomChangeRequest;
import com.renterp.domain.tenancy.dto.RoomChangeResponse;
import com.renterp.domain.tenancy.entity.RoomAssignment;
import com.renterp.domain.tenancy.entity.RoomChange;
import com.renterp.domain.tenancy.entity.RoomChangeMeter;
import com.renterp.domain.tenancy.entity.RoomChangeMeter.Direction;
import com.renterp.domain.tenancy.entity.TenantPropertyMembership;
import com.renterp.domain.tenancy.entity.TenantPropertyMembership.MembershipStatus;
import com.renterp.domain.tenancy.repository.RoomAssignmentRepository;
import com.renterp.domain.tenancy.repository.RoomChangeMeterRepository;
import com.renterp.domain.tenancy.repository.RoomChangeRepository;
import com.renterp.domain.tenancy.repository.TenantPropertyMembershipRepository;
import jakarta.persistence.EntityManager;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Batch 39: room change, as the flow map draws it (owner only).
 *
 * <ol>
 *   <li>The owner ticks rooms to remove and Available rooms to add (CR-45),
 *       picks the first day in the new rooms, then keeps or edits the rent
 *       (CR-46).</li>
 *   <li>Confirm: the change is final on its date (CR-63). Every current room
 *       assignment closes on that date and the new set opens on it, each room
 *       with its share of the total rent, so bills charge the old rent up to
 *       the move date and the new rent from it. Days already billed get the
 *       difference as a prorated line on the next bill.</li>
 *   <li>The meters whose link changes for the tenant (only on the old rooms,
 *       or only on the new ones) get a move-day reading task on the room-change
 *       card, opening N days before the date (CR-54, the property's
 *       {@code moveDayTaskDays}). A meter shared by old and new rooms is not
 *       read (CR-36 / CR-45). A move-out's closing task on the same meter and
 *       date serves both (MR-008).</li>
 *   <li>Billing never waits: a reading cuts the meter on its date; a task
 *       still undone when the meter's next task opens expires and the units
 *       are split by days (CR-63, CR-61).</li>
 * </ol>
 */
@Service
public class RoomChangeService {

    private static final Logger log = LogManager.getLogger(RoomChangeService.class);

    private final RoomChangeRepository changes;
    private final RoomChangeMeterRepository changeMeters;
    private final TenantPropertyMembershipRepository memberships;
    private final RoomAssignmentRepository assignments;
    private final RoomRepository rooms;
    private final FloorRepository floors;
    private final MembershipService membershipService;
    private final PropertyRepository properties;
    private final MeterRepository meters;
    private final MeterRoomCoverageRepository coverage;
    private final ReadingTaskService readingTasks;
    private final ReadingTaskRepository tasks;
    private final MeterReadingRepository readings;
    private final TenantBillRepository bills;
    private final BillingRunRepository runs;
    private final TenantBillAdjustmentRepository adjustments;
    private final NotificationService notifier;
    private final AccessGuard guard;
    private final EntityManager em;

    public RoomChangeService(RoomChangeRepository changes, RoomChangeMeterRepository changeMeters,
                             TenantPropertyMembershipRepository memberships, RoomAssignmentRepository assignments,
                             RoomRepository rooms, FloorRepository floors, MembershipService membershipService,
                             PropertyRepository properties, MeterRepository meters,
                             MeterRoomCoverageRepository coverage, ReadingTaskService readingTasks,
                             ReadingTaskRepository tasks, MeterReadingRepository readings, TenantBillRepository bills,
                             BillingRunRepository runs, TenantBillAdjustmentRepository adjustments,
                             NotificationService notifier, AccessGuard guard, EntityManager em) {
        this.changes = changes;
        this.changeMeters = changeMeters;
        this.memberships = memberships;
        this.assignments = assignments;
        this.rooms = rooms;
        this.floors = floors;
        this.membershipService = membershipService;
        this.properties = properties;
        this.meters = meters;
        this.coverage = coverage;
        this.readingTasks = readingTasks;
        this.tasks = tasks;
        this.readings = readings;
        this.bills = bills;
        this.runs = runs;
        this.adjustments = adjustments;
        this.notifier = notifier;
        this.guard = guard;
        this.em = em;
    }

    // ── Change ───────────────────────────────────────────────────────────────

    @Transactional
    public RoomChangeResponse change(UUID membershipId, RoomChangeRequest req) {
        TenantPropertyMembership m = memberships.findById(membershipId)
                .orElseThrow(() -> ApiException.notFound("MEMBERSHIP_NOT_FOUND", "Tenancy not found."));
        if (m.getStatus() != MembershipStatus.ACTIVE) {
            throw ApiException.badRequest("TENANCY_ENDED", "This tenancy has already ended.");
        }
        String date = req.getEffectiveDateBs();
        if (!BsCalendar.isValid(date)) {
            throw ApiException.badRequest("INVALID_DATE", "The date is not a valid BS date.");
        }
        Set<UUID> remove = new LinkedHashSet<>(req.getRemoveRoomIds() == null ? List.of() : req.getRemoveRoomIds());
        Set<UUID> add = new LinkedHashSet<>(req.getAddRoomIds() == null ? List.of() : req.getAddRoomIds());
        if (remove.isEmpty() && add.isEmpty()) {
            throw ApiException.badRequest("NO_CHANGE", "Tick a room to remove or a room to add.");
        }
        for (UUID id : add) {
            if (remove.contains(id)) {
                throw ApiException.badRequest("SAME_ROOM", "A room cannot be both removed and added.");
            }
        }

        // Lock every room involved in a fixed order (by id) so two changes cannot deadlock.
        List<RoomAssignment> current = assignments.findByMembershipIdAndEffectiveToBsIsNull(membershipId);
        Set<UUID> lockIds = new java.util.TreeSet<>(add);
        lockIds.addAll(remove);
        current.forEach(a -> lockIds.add(a.getRoomId()));
        lockIds.forEach(rooms::findByIdForUpdate);

        Map<UUID, RoomAssignment> byRoom = new HashMap<>();
        for (RoomAssignment a : current) byRoom.put(a.getRoomId(), a);
        for (UUID id : remove) {
            if (!byRoom.containsKey(id)) {
                throw ApiException.badRequest("NOT_IN_ROOM", "The tenant is not in " + roomName(id) + ".");
            }
        }
        for (UUID id : add) {
            if (byRoom.containsKey(id)) {
                throw ApiException.badRequest("ALREADY_IN_ROOM", "The tenant already has " + roomName(id) + ".");
            }
        }
        for (RoomAssignment a : current) {
            if (date.compareTo(a.getEffectiveFromBs()) <= 0) {
                throw ApiException.badRequest("INVALID_DATE",
                        "The date must be after the tenant moved into " + roomName(a.getRoomId()) + " ("
                                + a.getEffectiveFromBs() + ").");
            }
        }
        List<UUID> kept = current.stream().map(RoomAssignment::getRoomId).filter(id -> !remove.contains(id)).toList();
        if (kept.isEmpty() && add.isEmpty()) {
            throw ApiException.badRequest("KEEP_ONE_ROOM",
                    "The tenant needs at least one room. To end the tenancy, use Move out.");
        }
        for (UUID id : add) {
            requireAvailable(m, id);
        }
        // A tenant moving out cannot change rooms after their vacate date.
        List<String> vacate = em.createQuery("""
                select mo.plannedMoveOutBs from MoveOut mo where mo.membershipId = :mid
                  and mo.status in (com.renterp.domain.moveout.entity.MoveOut$Status.NOTICE_GIVEN,
                                    com.renterp.domain.moveout.entity.MoveOut$Status.APPROVED,
                                    com.renterp.domain.moveout.entity.MoveOut$Status.VACATED)
                """, String.class).setParameter("mid", membershipId).getResultList();
        if (!vacate.isEmpty() && date.compareTo(vacate.get(0)) > 0) {
            throw ApiException.conflict("MOVING_OUT",
                    "The tenant moves out on " + vacate.get(0) + ". Pick a date on or before it.");
        }

        BigDecimal oldRent = current.stream().map(RoomAssignment::getMonthlyRent)
                .filter(java.util.Objects::nonNull).reduce(BigDecimal.ZERO, BigDecimal::add)
                .setScale(2, RoundingMode.HALF_UP);
        BigDecimal newRent = (req.getMonthlyRent() != null ? req.getMonthlyRent() : oldRent)
                .setScale(2, RoundingMode.HALF_UP);

        // The new room set: kept rooms first (in their order), then the added ones.
        List<UUID> finalRooms = new ArrayList<>(kept);
        finalRooms.addAll(add);
        List<BigDecimal> rents = TenantOnboardingService.splitRent(newRent, finalRooms.size());

        // 1. Every current room closes on the date (history kept for billing).
        UUID endedId = null;
        for (RoomAssignment a : current) {
            a.setEffectiveToBs(date);
            assignments.saveAndFlush(a);
            if (remove.contains(a.getRoomId()) && endedId == null) {
                endedId = a.getId();
            }
        }
        // 2. The new set opens on it, each room with its share of the rent.
        UUID newId = null;
        for (int i = 0; i < finalRooms.size(); i++) {
            CreateRoomAssignmentRequest assign = new CreateRoomAssignmentRequest();
            assign.setRoomId(finalRooms.get(i));
            assign.setEffectiveFromBs(date);
            assign.setMonthlyRent(rents.get(i));
            RoomAssignmentResponse created = membershipService.assignRoom(membershipId, assign);
            if (add.contains(finalRooms.get(i)) && newId == null) {
                newId = created.getId();
            }
        }

        RoomChange rc = changes.saveAndFlush(RoomChange.builder()
                .membershipId(membershipId)
                .propertyId(m.getPropertyId())
                .effectiveBs(date)
                .removedRoomIds(join(remove))
                .addedRoomIds(join(add))
                .keptRoomIds(join(kept))
                .oldRent(oldRent)
                .newRent(newRent)
                .createdBy(guard.requireUser().userId())
                .build());

        // 3. CR-46: days already billed at the old rent get the difference on the next bill.
        BigDecimal adjustment = billedDifference(m, date, oldRent, newRent);
        if (adjustment.signum() != 0) {
            adjustments.save(TenantBillAdjustment.builder()
                    .membershipId(membershipId)
                    .propertyId(m.getPropertyId())
                    .adjustmentType(adjustment.signum() > 0 ? TenantBillAdjustment.AdjustmentType.CHARGE
                            : TenantBillAdjustment.AdjustmentType.CREDIT)
                    .source(TenantBillAdjustment.Source.MANUAL)
                    .amount(adjustment.abs())
                    .reason("Room change from " + date + ": rent " + oldRent.stripTrailingZeros().toPlainString()
                            + " → " + newRent.stripTrailingZeros().toPlainString() + " for days already billed")
                    .createdBy(guard.requireUser().userId())
                    .build());
            rc.setRentAdjustment(adjustment);
            changes.save(rc);
        }

        // 4. CR-36 / CR-45: meters whose link changes for this tenant.
        Set<UUID> oldRooms = byRoom.keySet();
        Set<UUID> newRooms = new LinkedHashSet<>(finalRooms);
        for (Meter meter : tenantMeters(m.getPropertyId())) {
            Set<UUID> covered = coverage.findActiveAsOf(meter.getId(), date).stream()
                    .map(MeterRoomCoverage::getRoomId).collect(Collectors.toSet());
            boolean before = oldRooms.stream().anyMatch(covered::contains);
            boolean after = newRooms.stream().anyMatch(covered::contains);
            if (before == after) {
                continue;   // shared by old and new rooms (or neither): not read
            }
            changeMeters.save(RoomChangeMeter.builder()
                    .roomChangeId(rc.getId())
                    .meterId(meter.getId())
                    .direction(before ? Direction.LEAVE : Direction.JOIN)
                    .build());
        }
        changeMeters.flush();
        sync(rc);

        notifier.toTenant(membershipId, Notification.Type.ROOM_CHANGED,
                roomNames(add.isEmpty() ? kept : add) + " · " + date, "ROOM_CHANGE", rc.getId());
        log.info("Room change - membership: {}, date: {}, removed: {}, added: {}, rent: {} -> {}, adjustment: {}",
                membershipId, date, remove.size(), add.size(), oldRent, newRent, adjustment);
        return response(rc, endedId, newId);
    }

    // ── Move-day tasks ───────────────────────────────────────────────────────

    /** Opens the move-day tasks that are due (N days before the date, CR-54). */
    @Transactional
    public void sync(RoomChange rc) {
        Property p = properties.findById(rc.getPropertyId()).orElse(null);
        if (p == null) {
            return;
        }
        String opens = BsCalendar.addDays(rc.getEffectiveBs(), -p.getMoveDayTaskDays());
        if (BsCalendar.today().compareTo(opens) < 0) {
            return;
        }
        for (RoomChangeMeter row : changeMeters.findByRoomChangeId(rc.getId())) {
            if (row.getTaskId() != null) {
                continue;
            }
            readingTasks.openMoveDay(rc.getPropertyId(), row.getMeterId(), rc.getMembershipId(), rc.getEffectiveBs(),
                    ReadingTask.Kind.ROOM_CHANGE).ifPresent(t -> {
                        row.setTaskId(t.getId());
                        changeMeters.save(row);
                    });
        }
    }

    /** Every morning: open the move-day tasks of upcoming and recent room changes. */
    @Scheduled(cron = "${app.room-change.task-cron:0 45 6 * * *}", zone = "Asia/Kathmandu")
    @Transactional
    public void dailyJob() {
        for (RoomChange rc : changes.findByEffectiveBsGreaterThanEqual(BsCalendar.addDays(BsCalendar.today(), -45))) {
            try {
                sync(rc);
            } catch (RuntimeException e) {
                log.warn("Room change task sync failed - change: {}: {}", rc.getId(), e.getMessage());
            }
        }
    }

    // ── Reading ──────────────────────────────────────────────────────────────

    @Transactional
    public List<RoomChangeResponse> forMembership(UUID membershipId) {
        List<RoomChange> list = changes.findByMembershipIdOrderByEffectiveBsDescCreatedAtDesc(membershipId);
        list.forEach(this::sync);
        return list.stream().map(rc -> response(rc, null, null)).toList();
    }

    @Transactional
    public RoomChangeResponse get(UUID id) {
        RoomChange rc = changes.findById(id)
                .orElseThrow(() -> ApiException.notFound("ROOM_CHANGE_NOT_FOUND", "Room change not found."));
        sync(rc);
        return response(rc, null, null);
    }

    public Optional<RoomChange> find(UUID id) {
        return changes.findById(id);
    }

    // ── Helpers ──────────────────────────────────────────────────────────────

    /**
     * CR-46: the rent difference for the days from [date] that issued bills
     * already charged at the old rent, prorated over each billed period.
     */
    BigDecimal billedDifference(TenantPropertyMembership m, String date, BigDecimal oldRent, BigDecimal newRent) {
        BigDecimal diff = newRent.subtract(oldRent);
        if (diff.signum() == 0) {
            return BigDecimal.ZERO;
        }
        BigDecimal total = BigDecimal.ZERO;
        for (TenantBill b : bills.findByMembershipIdAndStatusNot(m.getId(), TenantBill.Status.CANCELLED)) {
            if (b.getStatus() != TenantBill.Status.ISSUED || b.isSettlement() || b.getBillingRunId() == null
                    || b.getSupersededByBillId() != null) {
                continue;
            }
            BillingRun run = runs.findById(b.getBillingRunId()).orElse(null);
            if (run == null || run.getPeriodEndBs() == null || run.getPeriodEndBs().compareTo(date) < 0) {
                continue;
            }
            String from = run.getPeriodStartBs().compareTo(date) > 0 ? run.getPeriodStartBs() : date;
            long days = BsCalendar.inclusiveDays(from, run.getPeriodEndBs());
            long inPeriod = BsCalendar.inclusiveDays(run.getPeriodStartBs(), run.getPeriodEndBs());
            if (days <= 0 || inPeriod <= 0) {
                continue;
            }
            total = total.add(diff.multiply(BigDecimal.valueOf(days))
                    .divide(BigDecimal.valueOf(inPeriod), 2, RoundingMode.HALF_UP));
        }
        return total;
    }

    private void requireAvailable(TenantPropertyMembership m, UUID roomId) {
        Room room = rooms.findById(roomId)
                .orElseThrow(() -> ApiException.badRequest("ROOM_NOT_FOUND", "That room does not exist."));
        Floor floor = floors.findById(room.getFloorId())
                .orElseThrow(() -> ApiException.badRequest("ROOM_NOT_FOUND", "That room does not exist."));
        if (!floor.getPropertyId().equals(m.getPropertyId())) {
            throw ApiException.badRequest("ROOM_NOT_IN_PROPERTY", "That room belongs to a different property.");
        }
        if (!room.isActive() || !floor.isActive()) {
            throw ApiException.badRequest("ROOM_INACTIVE", "Room " + room.getName() + " has been removed.");
        }
        if (assignments.findFirstByRoomIdAndEffectiveToBsIsNull(roomId).isPresent()) {
            throw ApiException.conflict("ROOM_OCCUPIED", "Room " + room.getName() + " already has a tenant.");
        }
    }

    private List<Meter> tenantMeters(UUID propertyId) {
        return em.createQuery("""
                select m from Meter m where m.propertyId = :pid and m.active = true
                  and m.status = com.renterp.domain.meter.entity.Meter$MeterStatus.ACTIVE
                  and m.meterType = com.renterp.domain.meter.entity.Meter$MeterType.TENANT_SUPPLY
                  and m.meterPurpose = com.renterp.domain.meter.entity.Meter$MeterPurpose.ELECTRICITY
                order by m.label
                """, Meter.class).setParameter("pid", propertyId).getResultList();
    }

    private RoomChangeResponse response(RoomChange rc, UUID endedId, UUID newId) {
        Property p = properties.findById(rc.getPropertyId()).orElse(null);
        String opens = p == null ? rc.getEffectiveBs()
                : BsCalendar.addDays(rc.getEffectiveBs(), -p.getMoveDayTaskDays());
        List<RoomChangeResponse.MeterLine> lines = new ArrayList<>();
        for (RoomChangeMeter row : changeMeters.findByRoomChangeId(rc.getId())) {
            String label = meters.findById(row.getMeterId()).map(Meter::getLabel).orElse("");
            String status = "WAITING";
            BigDecimal value = null;
            String readOn = null;
            if (row.getTaskId() != null) {
                Optional<ReadingTask> t = tasks.findById(row.getTaskId());
                if (t.isPresent()) {
                    status = t.get().getStatus().name();
                    if (t.get().getReadingId() != null) {
                        Optional<MeterReading> r = readings.findById(t.get().getReadingId());
                        value = r.map(MeterReading::getReadingValue).orElse(null);
                        readOn = r.map(MeterReading::getReadingDateBs).orElse(null);
                    }
                }
            }
            lines.add(new RoomChangeResponse.MeterLine(row.getMeterId(), label, row.getDirection().name(),
                    row.getTaskId(), status, value, readOn));
        }
        lines.sort(Comparator.comparing(RoomChangeResponse.MeterLine::label));
        return new RoomChangeResponse(rc.getId(), rc.getMembershipId(), rc.getEffectiveBs(),
                refs(rc.getRemovedRoomIds()), refs(rc.getAddedRoomIds()), refs(rc.getKeptRoomIds()),
                rc.getOldRent(), rc.getNewRent(), rc.getRentAdjustment(), opens, lines, endedId, newId);
    }

    private List<RoomChangeResponse.RoomRef> refs(String ids) {
        List<RoomChangeResponse.RoomRef> out = new ArrayList<>();
        for (UUID id : split(ids)) {
            out.add(new RoomChangeResponse.RoomRef(id, roomName(id)));
        }
        return out;
    }

    private String roomName(UUID id) {
        return rooms.findById(id).map(Room::getName).orElse("the room");
    }

    private String roomNames(java.util.Collection<UUID> ids) {
        return ids.stream().map(this::roomName).collect(Collectors.joining(", "));
    }

    static String join(java.util.Collection<UUID> ids) {
        return ids.stream().map(UUID::toString).collect(Collectors.joining(","));
    }

    static List<UUID> split(String ids) {
        if (ids == null || ids.isBlank()) {
            return List.of();
        }
        return Arrays.stream(ids.split(",")).map(String::trim).filter(s -> !s.isEmpty()).map(UUID::fromString)
                .toList();
    }
}
