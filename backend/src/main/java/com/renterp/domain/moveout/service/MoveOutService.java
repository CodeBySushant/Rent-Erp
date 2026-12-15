package com.renterp.domain.moveout.service;

import com.renterp.common.exception.ApiException;
import com.renterp.common.util.BsCalendar;
import com.renterp.domain.auth.security.AccessGuard;
import com.renterp.domain.auth.security.AuthUser;
import com.renterp.domain.billing.entity.TenantBill;
import com.renterp.domain.billing.repository.TenantBillRepository;
import com.renterp.domain.meter.entity.Meter;
import com.renterp.domain.moveout.dto.ForceVacateRequest;
import com.renterp.domain.moveout.dto.MoveOutNoticeRequest;
import com.renterp.domain.moveout.dto.MoveOutOptionsResponse;
import com.renterp.domain.moveout.dto.MoveOutResponse;
import com.renterp.domain.moveout.dto.RejectMoveOutRequest;
import com.renterp.domain.moveout.entity.MoveOut;
import com.renterp.domain.moveout.entity.MoveOut.Kind;
import com.renterp.domain.moveout.entity.MoveOut.Path;
import com.renterp.domain.moveout.entity.MoveOut.Status;
import com.renterp.domain.moveout.repository.MoveOutRepository;
import com.renterp.domain.meterreading.service.ReadingTaskService;
import com.renterp.domain.notification.entity.Notification;
import com.renterp.domain.notification.service.NotificationService;
import com.renterp.domain.property.entity.Property;
import com.renterp.domain.property.repository.PropertyRepository;
import com.renterp.domain.structure.entity.Room;
import com.renterp.domain.structure.repository.RoomRepository;
import com.renterp.domain.tenancy.dto.TerminateMembershipRequest;
import com.renterp.domain.tenancy.entity.RoomAssignment;
import com.renterp.domain.tenancy.entity.TenantPropertyMembership;
import com.renterp.domain.tenancy.entity.TenantPropertyMembership.MembershipStatus;
import com.renterp.domain.tenancy.repository.RoomAssignmentRepository;
import com.renterp.domain.tenancy.repository.TenantProfileRepository;
import com.renterp.domain.tenancy.repository.TenantPropertyMembershipRepository;
import com.renterp.domain.tenancy.service.MembershipService;
import com.renterp.domain.tenantfinance.entity.TenantDeposit;
import com.renterp.domain.tenantfinance.entity.TenantDeposit.DepositStatus;
import com.renterp.domain.tenantfinance.repository.TenantDepositRepository;
import com.renterp.domain.tenantfinance.service.AdvanceLedgerService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Move-out (flow map "Move-out: every way it starts", rebuilt in batch 38).
 *
 * <ul>
 *   <li><b>Tenant request</b> (CR-22): one of the next 4 cycle ends or any later
 *       date; the notice shortfall is shown to the owner, who approves or rejects
 *       it; the date cannot be edited. Rejected: the tenant may ask again.</li>
 *   <li><b>Force Vacate</b> (CR-47): the owner gives a reason and a date (a past
 *       date is allowed). When the tenant is already in a move-out the owner is
 *       warned first; the new one replaces one whose settlement is not issued.</li>
 *   <li><b>Path</b> (CR-22/27, CR-47): decided on the day it is approved
 *       ({@link MoveOutRules#classify}); a Force Vacate the same way.</li>
 *   <li><b>Closing reading</b> (CR-54): Path A/B, a task per meter on the
 *       leaver's rooms opens N days before the vacate date; Path C uses the
 *       usual monthly reading (CR-08), which cannot be skipped (CR-60).</li>
 *   <li><b>Vacate date</b>: the tenancy ends that day (rooms become free); the
 *       settlement and the deposit refund continue after it, and the former
 *       tenant still sees and pays old balances (CR-21).</li>
 *   <li><b>Change of mind</b>: before the settlement bill is generated and while
 *       the tenancy is still on, the tenant asks to cancel and the owner
 *       approves; a draft settlement bill is dropped.</li>
 * </ul>
 * The settlement itself is {@link SettlementService}; refunds are
 * {@link com.renterp.domain.tenantfinance.service.DepositRefundService}.
 */
@Slf4j
@Service
public class MoveOutService {

    private final NotificationService notifier;
    private final MoveOutRepository moveOuts;
    private final TenantPropertyMembershipRepository memberships;
    private final TenantProfileRepository profiles;
    private final PropertyRepository properties;
    private final TenantBillRepository bills;
    private final TenantDepositRepository deposits;
    private final MembershipService membershipService;
    private final RoomAssignmentRepository assignments;
    private final RoomRepository rooms;
    private final AccessGuard guard;
    private final AdvanceLedgerService advanceLedger;
    private final ReadingTaskService readingTasks;
    private final SettlementService settlements;

    public MoveOutService(MoveOutRepository moveOuts, TenantPropertyMembershipRepository memberships,
                          TenantProfileRepository profiles, PropertyRepository properties, TenantBillRepository bills,
                          TenantDepositRepository deposits, MembershipService membershipService,
                          RoomAssignmentRepository assignments, RoomRepository rooms, AccessGuard guard,
                          NotificationService notifier, AdvanceLedgerService advanceLedger,
                          ReadingTaskService readingTasks, SettlementService settlements) {
        this.moveOuts = moveOuts;
        this.memberships = memberships;
        this.profiles = profiles;
        this.properties = properties;
        this.bills = bills;
        this.deposits = deposits;
        this.membershipService = membershipService;
        this.assignments = assignments;
        this.rooms = rooms;
        this.guard = guard;
        this.notifier = notifier;
        this.advanceLedger = advanceLedger;
        this.readingTasks = readingTasks;
        this.settlements = settlements;
    }

    // ── The date picker (CR-22) ──────────────────────────────────────────────

    @Transactional(readOnly = true)
    public MoveOutOptionsResponse options(UUID membershipId) {
        TenantPropertyMembership m = activeMembership(membershipId);
        Property p = properties.findById(m.getPropertyId()).orElseThrow();
        String today = BsCalendar.today();
        return new MoveOutOptionsResponse(today, MoveOutRules.listedCycleEnds(today), p.getVacancyNoticePeriodDays(),
                m.getStartedAtBs());
    }

    // ── Tenant request (or an owner's plain notice) ─────────────────────────

    /**
     * The tenant asks to move out on a date (today or later). An owner using
     * this (or approving a vacate request) gives an approved notice at once.
     */
    @Transactional
    public MoveOutResponse giveNotice(UUID membershipId, MoveOutNoticeRequest req) {
        AuthUser user = guard.requireUser();
        TenantPropertyMembership m = activeMembership(membershipId);
        if (moveOuts.findFirstByMembershipIdAndStatusIn(membershipId, MoveOut.OPEN).isPresent()) {
            throw ApiException.conflict("MOVE_OUT_PENDING", "A move-out is already open for this tenant.");
        }
        String today = BsCalendar.today();
        String date = req.getPlannedMoveOutBs();
        requireDate(date);
        if (date.compareTo(today) < 0) {
            throw ApiException.badRequest("DATE_IN_PAST", "Choose today or a later date.");
        }
        requireAfterStart(m, date);
        Property p = properties.findById(m.getPropertyId()).orElseThrow();
        int noticeDays = p.getVacancyNoticePeriodDays();
        int shortfall = MoveOutRules.noticeShortfall(today, date, noticeDays);
        boolean byTenant = isTenantOf(m, user);
        MoveOut mo = MoveOut.builder()
                .membershipId(membershipId)
                .propertyId(m.getPropertyId())
                .kind(Kind.REQUEST)
                .status(Status.NOTICE_GIVEN)
                .requestedBy(user.userId())
                .requestedByTenant(byTenant)
                .noticeDateBs(today)
                .plannedMoveOutBs(date)
                .shortNotice(shortfall > 0)
                .noticeDays(noticeDays)
                .noticeShortfallDays(shortfall)
                .reason(blankToNull(req.getReason()))
                .build();
        if (!byTenant) {
            markApproved(mo, user.userId(), today);
        }
        MoveOut saved = moveOuts.save(mo);
        log.info("Move-out request - membership: {}, date: {}, by tenant: {}, shortfall: {}", membershipId, date,
                byTenant, shortfall);
        String who = tenantName(m);
        if (byTenant) {
            notifier.toPropertyStaff(m.getPropertyId(), Notification.Type.MOVE_OUT_NOTICE,
                    who + " · " + date + (shortfall > 0 ? " · " + shortfall + " days short of notice" : ""),
                    "MOVE_OUT", saved.getId());
        } else {
            notifier.toTenant(membershipId, Notification.Type.MOVE_OUT_NOTICE, date, "MOVE_OUT", saved.getId());
            afterApproval(saved);
        }
        return response(saved);
    }

    /** The owner approves the tenant's request; the date is not changed (CR-22). */
    @Transactional
    public MoveOutResponse approve(UUID moveOutId) {
        AuthUser user = guard.requireUser();
        MoveOut mo = lockOpen(moveOutId);
        if (mo.getStatus() != Status.NOTICE_GIVEN) {
            throw ApiException.conflict("MOVE_OUT_APPROVED", "This move-out is already approved.");
        }
        activeMembership(mo.getMembershipId());
        markApproved(mo, user.userId(), BsCalendar.today());
        MoveOut saved = moveOuts.save(mo);
        log.info("Move-out approved - membership: {}, date: {}, path: {}", mo.getMembershipId(),
                mo.getPlannedMoveOutBs(), mo.getPath());
        notifier.toTenant(mo.getMembershipId(), Notification.Type.MOVE_OUT_APPROVED, mo.getPlannedMoveOutBs(),
                "MOVE_OUT", saved.getId());
        afterApproval(saved);
        return response(saved);
    }

    /** The owner rejects the request: the tenant may send a new one. */
    @Transactional
    public MoveOutResponse reject(UUID moveOutId, RejectMoveOutRequest req) {
        AuthUser user = guard.requireUser();
        MoveOut mo = lockOpen(moveOutId);
        if (mo.getStatus() != Status.NOTICE_GIVEN) {
            throw ApiException.conflict("MOVE_OUT_APPROVED", "Only a request waiting for you can be rejected.");
        }
        mo.setStatus(Status.REJECTED);
        mo.setRejectedBy(user.userId());
        mo.setRejectedAt(Instant.now());
        mo.setRejectReason(req == null ? null : blankToNull(req.getReason()));
        MoveOut saved = moveOuts.save(mo);
        log.info("Move-out rejected - membership: {}", mo.getMembershipId());
        notifier.toTenant(mo.getMembershipId(), Notification.Type.MOVE_OUT_REJECTED,
                mo.getPlannedMoveOutBs() + (saved.getRejectReason() == null ? "" : " · " + saved.getRejectReason()),
                "MOVE_OUT", saved.getId());
        return response(saved);
    }

    // ── Force Vacate (CR-47) ─────────────────────────────────────────────────

    @Transactional
    public MoveOutResponse forceVacate(UUID membershipId, ForceVacateRequest req) {
        AuthUser user = guard.requireUser();
        TenantPropertyMembership m = activeMembership(membershipId);
        String date = req.getVacateBs();
        requireDate(date);
        requireAfterStart(m, date);
        Optional<MoveOut> existing = moveOuts.findFirstByMembershipIdAndStatusIn(membershipId, MoveOut.OPEN);
        if (existing.isPresent()) {
            MoveOut old = existing.get();
            if (old.getStatus() == Status.VACATED) {
                throw ApiException.conflict("ALREADY_VACATED", "This tenant already moved out on "
                        + old.getPlannedMoveOutBs() + ". Finish that settlement instead.");
            }
            if (!req.isReplaceExisting()) {
                throw ApiException.conflict("VACATE_IN_PROGRESS", tenantName(m) + " already has a move-out for "
                        + old.getPlannedMoveOutBs() + " (" + (old.getStatus() == Status.NOTICE_GIVEN
                        ? "waiting for your approval" : "approved") + "). Force Vacate replaces it.");
            }
        }
        String today = BsCalendar.today();
        Property p = properties.findById(m.getPropertyId()).orElseThrow();
        int noticeDays = p.getVacancyNoticePeriodDays();
        int shortfall = MoveOutRules.noticeShortfall(today, date, noticeDays);
        MoveOut replaced = null;
        if (existing.isPresent()) {
            replaced = lockOpen(existing.get().getId());
            close(replaced, Status.REPLACED);
            moveOuts.saveAndFlush(replaced);
        }
        MoveOut mo = MoveOut.builder()
                .membershipId(membershipId)
                .propertyId(m.getPropertyId())
                .kind(Kind.FORCE_VACATE)
                .status(Status.NOTICE_GIVEN)
                .requestedBy(user.userId())
                .requestedByTenant(false)
                .noticeDateBs(today)
                .plannedMoveOutBs(date)
                .shortNotice(shortfall > 0)
                .noticeDays(noticeDays)
                .noticeShortfallDays(shortfall)
                .reason(req.getReason().trim())
                .build();
        markApproved(mo, user.userId(), today);
        MoveOut saved = moveOuts.save(mo);
        if (replaced != null) {
            replaced.setReplacedBy(saved.getId());
            moveOuts.save(replaced);
        }
        log.info("Force Vacate - membership: {}, date: {}, path: {}, replaced: {}", membershipId, date,
                saved.getPath(), replaced == null ? null : replaced.getId());
        notifier.toTenant(membershipId, Notification.Type.MOVE_OUT_FORCED, date + " · " + saved.getReason(),
                "MOVE_OUT", saved.getId());
        afterApproval(saved);
        return response(saved);
    }

    // ── Change of mind ───────────────────────────────────────────────────────

    /**
     * The tenant asks to cancel: a request still waiting is withdrawn at once;
     * an approved one waits for the owner.
     */
    @Transactional
    public MoveOutResponse requestCancel(UUID moveOutId) {
        MoveOut mo = lockOpen(moveOutId);
        requireCancellable(mo);
        if (mo.getStatus() == Status.NOTICE_GIVEN) {
            close(mo, Status.CANCELLED);
            return response(moveOuts.save(mo));
        }
        if (mo.getCancelRequestedAt() == null) {
            mo.setCancelRequestedAt(Instant.now());
            moveOuts.save(mo);
            memberships.findById(mo.getMembershipId()).ifPresent(m ->
                    notifier.toPropertyStaff(m.getPropertyId(), Notification.Type.MOVE_OUT_CANCEL_REQUESTED,
                            tenantName(m) + " · " + mo.getPlannedMoveOutBs(), "MOVE_OUT", mo.getId()));
        }
        return response(mo);
    }

    /** The owner cancels the move-out (approving the tenant's change of mind, or their own). */
    @Transactional
    public MoveOutResponse cancel(UUID moveOutId) {
        MoveOut mo = lockOpen(moveOutId);
        requireCancellable(mo);
        close(mo, Status.CANCELLED);
        MoveOut saved = moveOuts.save(mo);
        log.info("Move-out cancelled - membership: {}", mo.getMembershipId());
        notifier.toTenant(mo.getMembershipId(), Notification.Type.MOVE_OUT_CANCELLED, mo.getPlannedMoveOutBs(),
                "MOVE_OUT", saved.getId());
        return response(saved);
    }

    /** The owner keeps the move-out: the tenant's cancel request is declined. */
    @Transactional
    public MoveOutResponse declineCancel(UUID moveOutId) {
        MoveOut mo = lockOpen(moveOutId);
        if (mo.getCancelRequestedAt() == null) {
            throw ApiException.conflict("NO_CANCEL_REQUEST", "The tenant has not asked to cancel.");
        }
        mo.setCancelRequestedAt(null);
        MoveOut saved = moveOuts.save(mo);
        notifier.toTenant(mo.getMembershipId(), Notification.Type.MOVE_OUT_APPROVED,
                mo.getPlannedMoveOutBs() + " · the move-out stays", "MOVE_OUT", saved.getId());
        return response(saved);
    }

    private void requireCancellable(MoveOut mo) {
        if (mo.getStatus() == Status.VACATED) {
            throw ApiException.conflict("ALREADY_VACATED", "The tenancy already ended on "
                    + mo.getPlannedMoveOutBs() + "; this move-out can no longer be cancelled.");
        }
        Optional<TenantBill> bill = settlements.liveBill(mo);
        if (bill.isPresent() && bill.get().getStatus() == TenantBill.Status.ISSUED) {
            throw ApiException.conflict("SETTLEMENT_ISSUED", "The settlement bill is already sent.");
        }
    }

    /** Closes a move-out: drops its draft bill and its untouched closing tasks. */
    private void close(MoveOut mo, Status status) {
        settlements.liveBill(mo).filter(b -> b.getStatus() == TenantBill.Status.DRAFT)
                .ifPresent(b -> settlements.cancelDraft(mo, b));
        if (mo.getStatus() == Status.APPROVED) {
            Property p = properties.findById(mo.getPropertyId()).orElseThrow();
            for (Meter meter : settlements.leaverMeters(mo, p)) {
                if (!sharedWithAnother(mo, meter)) {
                    readingTasks.closeClosing(meter.getId(), mo.getPlannedMoveOutBs());
                }
            }
        }
        mo.setStatus(status);
        mo.setCancelledAt(Instant.now());
        mo.setCancelRequestedAt(null);
    }

    /** MR-008: another approved move-out on this meter and date still needs the shared closing task. */
    private boolean sharedWithAnother(MoveOut mo, Meter meter) {
        Property p = properties.findById(mo.getPropertyId()).orElseThrow();
        return moveOuts.findByPropertyIdAndStatusIn(mo.getPropertyId(), List.of(Status.APPROVED)).stream()
                .filter(o -> !o.getId().equals(mo.getId()))
                .filter(o -> o.getPlannedMoveOutBs().equals(mo.getPlannedMoveOutBs()))
                .anyMatch(o -> settlements.leaverMeters(o, p).stream().anyMatch(x -> x.getId().equals(meter.getId())));
    }

    // ── After approval, and every day ────────────────────────────────────────

    private void markApproved(MoveOut mo, UUID by, String todayBs) {
        mo.setStatus(Status.APPROVED);
        mo.setApprovedBy(by);
        mo.setApprovedAt(Instant.now());
        mo.setPath(MoveOutRules.classify(mo.getPlannedMoveOutBs(), todayBs));
    }

    /** Closing tasks due now, and the tenancy ends now when the vacate date has come. */
    private void afterApproval(MoveOut mo) {
        openClosingTasksIfDue(mo, BsCalendar.today());
        if (mo.getPlannedMoveOutBs().compareTo(BsCalendar.today()) <= 0) {
            vacate(mo);
        }
    }

    /** Every morning: closing tasks that are due, and tenancies whose vacate date has come. */
    @Scheduled(cron = "${app.move-outs.daily-cron:0 40 6 * * *}", zone = "Asia/Kathmandu")
    @Transactional
    public void dailyJob() {
        int n = sync(null);
        if (n > 0) {
            log.info("Move-outs moved on: {}", n);
        }
    }

    /**
     * Moves approved move-outs on: opens closing tasks that are due and ends
     * tenancies whose vacate date has come. For one property (when listing its
     * move-outs) or all. Returns how many tenancies ended.
     */
    @Transactional
    public int sync(UUID propertyId) {
        String today = BsCalendar.today();
        List<MoveOut> live = propertyId == null
                ? moveOuts.findByStatusIn(List.of(Status.APPROVED, Status.SETTLED))
                : moveOuts.findByPropertyIdAndStatusIn(propertyId, List.of(Status.APPROVED, Status.SETTLED));
        int ended = 0;
        for (MoveOut mo : live) {
            TenantPropertyMembership m = memberships.findById(mo.getMembershipId()).orElse(null);
            if (m == null || m.getStatus() != MembershipStatus.ACTIVE) {
                continue;
            }
            if (mo.getPath() == null) {
                mo.setPath(SettlementService.pathOf(mo));
                moveOuts.save(mo);
            }
            if (mo.getStatus() == Status.APPROVED) {
                openClosingTasksIfDue(mo, today);
            }
            if (mo.getPlannedMoveOutBs().compareTo(today) <= 0) {
                vacate(mo);
                ended++;
            }
        }
        return ended;
    }

    /** CR-54: Path A/B closing tasks open N days before the vacate date. */
    private void openClosingTasksIfDue(MoveOut mo, String today) {
        Path path = mo.getPath() == null ? SettlementService.pathOf(mo) : mo.getPath();
        if (path == Path.C || mo.getStatus() != Status.APPROVED) {
            return;
        }
        Property p = properties.findById(mo.getPropertyId()).orElseThrow();
        String opens = BsCalendar.addDays(mo.getPlannedMoveOutBs(), -p.getMoveDayTaskDays());
        if (today.compareTo(opens) < 0) {
            return;
        }
        for (Meter meter : settlements.leaverMeters(mo, p)) {
            readingTasks.openClosing(mo.getPropertyId(), meter.getId(), mo.getMembershipId(),
                    mo.getPlannedMoveOutBs());
        }
    }

    /** The vacate date has come: the tenancy ends that day and the rooms become free. */
    private void vacate(MoveOut mo) {
        TenantPropertyMembership m = memberships.findById(mo.getMembershipId()).orElse(null);
        if (m == null || m.getStatus() != MembershipStatus.ACTIVE) {
            return;
        }
        TerminateMembershipRequest t = new TerminateMembershipRequest();
        t.setEndedAtBs(mo.getPlannedMoveOutBs());
        t.setReason(mo.getKind() == Kind.FORCE_VACATE ? "Force Vacate" : "Moved out");
        membershipService.terminate(m.getId(), t);
        if (mo.getStatus() == Status.APPROVED) {
            mo.setStatus(Status.VACATED);
        }
        mo.setVacatedAt(Instant.now());
        mo.setCancelRequestedAt(null);
        moveOuts.save(mo);
        log.info("Tenancy ended on vacate date - membership: {}, date: {}, path: {}", m.getId(),
                mo.getPlannedMoveOutBs(), mo.getPath());
    }

    // ── Reads ────────────────────────────────────────────────────────────────

    @Transactional(readOnly = true)
    public Optional<MoveOutResponse> latest(UUID membershipId) {
        return moveOuts.findFirstByMembershipIdOrderByCreatedAtDesc(membershipId).map(this::response);
    }

    @Transactional(readOnly = true)
    public MoveOutResponse get(UUID moveOutId) {
        return moveOuts.findById(moveOutId).map(this::response)
                .orElseThrow(() -> ApiException.notFound("MOVE_OUT_NOT_FOUND", "Move-out not found."));
    }

    @Transactional
    public List<MoveOutResponse> forProperty(UUID propertyId, Status status) {
        sync(propertyId);
        List<MoveOut> list = status == null ? moveOuts.findByPropertyIdOrderByCreatedAtDesc(propertyId)
                : moveOuts.findByPropertyIdAndStatusOrderByPlannedMoveOutBsAsc(propertyId, status);
        return list.stream().map(this::response).toList();
    }

    // ── Helpers ──────────────────────────────────────────────────────────────

    private MoveOut lockOpen(UUID id) {
        MoveOut mo = moveOuts.findByIdForUpdate(id)
                .orElseThrow(() -> ApiException.notFound("MOVE_OUT_NOT_FOUND", "Move-out not found."));
        if (!mo.getStatus().isOpen()) {
            throw ApiException.conflict("MOVE_OUT_CLOSED", "This move-out is already "
                    + mo.getStatus().name().toLowerCase() + ".");
        }
        return mo;
    }

    private TenantPropertyMembership activeMembership(UUID id) {
        TenantPropertyMembership m = memberships.findById(id)
                .orElseThrow(() -> ApiException.notFound("MEMBERSHIP_NOT_FOUND", "Tenancy not found."));
        if (m.getStatus() != MembershipStatus.ACTIVE) {
            throw ApiException.badRequest("TENANCY_ENDED", "This tenancy has already ended.");
        }
        return m;
    }

    private static void requireAfterStart(TenantPropertyMembership m, String date) {
        if (m.getStartedAtBs() != null && date.compareTo(m.getStartedAtBs()) < 0) {
            throw ApiException.badRequest("INVALID_DATE", "The date is before the tenant moved in ("
                    + m.getStartedAtBs() + ").");
        }
    }

    private boolean isTenantOf(TenantPropertyMembership m, AuthUser user) {
        return profiles.findById(m.getTenantProfileId())
                .map(tp -> user.userId().equals(tp.getUserId())).orElse(false);
    }

    private String tenantName(TenantPropertyMembership m) {
        return profiles.findById(m.getTenantProfileId()).map(tp -> tp.getFullName()).orElse("");
    }

    private MoveOutResponse response(MoveOut mo) {
        TenantPropertyMembership m = memberships.findById(mo.getMembershipId()).orElse(null);
        String name = m == null ? null : tenantName(m);
        String vacate = mo.getPlannedMoveOutBs();
        List<UUID> roomIds = assignments.findByMembershipIdOrderByEffectiveFromBsAsc(mo.getMembershipId()).stream()
                .filter(a -> a.getEffectiveFromBs().compareTo(vacate) <= 0
                        && (a.getEffectiveToBs() == null || a.getEffectiveToBs().compareTo(vacate) >= 0))
                .map(RoomAssignment::getRoomId).toList();
        String roomNames = rooms.findAllById(roomIds).stream().map(Room::getName).sorted()
                .collect(Collectors.joining(", "));
        BigDecimal previewOutstanding = null;
        BigDecimal previewDeposit = null;
        BigDecimal previewAdvance = null;
        if (mo.getStatus().isOpen()) {
            previewAdvance = advanceLedger.available(mo.getMembershipId());
            previewOutstanding = bills.findByMembershipIdAndStatusNot(mo.getMembershipId(), TenantBill.Status.CANCELLED)
                    .stream().filter(b -> b.getStatus() == TenantBill.Status.ISSUED && b.getSupersededByBillId() == null)
                    .map(TenantBill::getBalanceDue).reduce(BigDecimal.ZERO, BigDecimal::add);
            previewDeposit = deposits.findByMembershipId(mo.getMembershipId())
                    .filter(d -> d.getStatus() == DepositStatus.HELD)
                    .map(TenantDeposit::getAmount).orElse(BigDecimal.ZERO);
        }
        String billStatus = settlements.liveBill(mo).map(b -> b.getStatus().name()).orElse(null);
        boolean ended = m != null && m.getStatus() != MembershipStatus.ACTIVE;
        return MoveOutResponse.of(mo, name, roomNames.isEmpty() ? null : roomNames, previewOutstanding,
                previewDeposit, previewAdvance, billStatus, ended);
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    private static void requireDate(String bs) {
        if (!BsCalendar.isValid(bs)) {
            throw ApiException.badRequest("INVALID_DATE", "That is not a valid BS date.");
        }
    }
}
