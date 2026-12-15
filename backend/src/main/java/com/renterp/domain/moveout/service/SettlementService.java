package com.renterp.domain.moveout.service;

import com.renterp.common.exception.ApiException;
import com.renterp.common.util.BsCalendar;
import com.renterp.domain.auth.security.AccessGuard;
import com.renterp.domain.auth.security.AuthUser;
import com.renterp.domain.billing.dto.BillLineItem;
import com.renterp.domain.billing.entity.BillingRun;
import com.renterp.domain.billing.entity.TenantBill;
import com.renterp.domain.billing.repository.BillingRunRepository;
import com.renterp.domain.billing.repository.TenantBillRepository;
import com.renterp.domain.billing.service.CarryForwardService;
import com.renterp.domain.meter.entity.Meter;
import com.renterp.domain.meter.entity.Meter.MeterType;
import com.renterp.domain.meter.entity.MeterRoomCoverage;
import com.renterp.domain.meter.repository.MeterRepository;
import com.renterp.domain.meter.repository.MeterRoomCoverageRepository;
import com.renterp.domain.meterreading.entity.MeterReading;
import com.renterp.domain.meterreading.entity.MeterReading.ReadingStatus;
import com.renterp.domain.meterreading.entity.MeterReading.ReadingType;
import com.renterp.domain.meterreading.entity.ReadingTask;
import com.renterp.domain.meterreading.repository.MeterReadingRepository;
import com.renterp.domain.meterreading.repository.ReadingTaskRepository;
import com.renterp.domain.moveout.dto.GenerateSettlementRequest;
import com.renterp.domain.moveout.dto.SettlementChargeRequest;
import com.renterp.domain.moveout.dto.SettlementMeterRequest;
import com.renterp.domain.moveout.dto.SettlementResponse;
import com.renterp.domain.moveout.entity.MoveOut;
import com.renterp.domain.moveout.entity.MoveOut.Path;
import com.renterp.domain.moveout.entity.MoveOut.Status;
import com.renterp.domain.moveout.entity.MoveOutCharge;
import com.renterp.domain.moveout.entity.MoveOutMeter;
import com.renterp.domain.moveout.entity.MoveOutMeter.Mode;
import com.renterp.domain.moveout.repository.MoveOutChargeRepository;
import com.renterp.domain.moveout.repository.MoveOutMeterRepository;
import com.renterp.domain.moveout.repository.MoveOutRepository;
import com.renterp.domain.notification.entity.Notification;
import com.renterp.domain.notification.service.NotificationService;
import com.renterp.domain.payment.entity.Payment;
import com.renterp.domain.payment.repository.PaymentRepository;
import com.renterp.domain.property.entity.Property;
import com.renterp.domain.property.repository.PropertyRepository;
import com.renterp.domain.structure.entity.Room;
import com.renterp.domain.structure.repository.RoomRepository;
import com.renterp.domain.tenancy.entity.RoomAssignment;
import com.renterp.domain.tenancy.entity.TenantPropertyMembership;
import com.renterp.domain.tenancy.repository.RoomAssignmentRepository;
import com.renterp.domain.tenancy.repository.TenantProfileRepository;
import com.renterp.domain.tenancy.repository.TenantPropertyMembershipRepository;
import com.renterp.domain.tenantfinance.entity.DepositRefund;
import com.renterp.domain.tenantfinance.repository.DepositRefundRepository;
import com.renterp.domain.tenantfinance.service.AdvanceLedgerService;
import com.renterp.domain.tenantfinance.service.DepositRefundService;
import jakarta.persistence.EntityManager;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Batch 38: the settlement event and the settlement bill (flow map "Path A / B
 * settlement and electricity" and "Path C settlement"; CR-13, CR-17, CR-48,
 * CR-49, CR-60, CR-61, MR-010).
 *
 * <p><b>When it opens.</b> Path A: once the move-out is approved. Path B: once
 * the normal bill of the vacate month is sent. Path C: once the tenancy has
 * ended; there is no closing task, the month's usual monthly reading closes it.
 *
 * <p><b>Electricity.</b> Each meter on the leaver's rooms is closed one way:
 * <ul>
 *   <li>READING: the closing reading (Path A/B: the closing task's; Path C: the
 *       monthly reading of the period the vacate date falls in) cuts the meter;
 *       the leaver pays their equal share of every stretch up to it among the
 *       tenants present in that stretch.</li>
 *   <li>ESTIMATE (CR-49): one estimate of the leaver's units - their average
 *       daily share over their last two billed months (else the last one) times
 *       the days since their last bill; not possible with no billed month. It is
 *       final; the stayers then pay at most the stretch units minus it.</li>
 *   <li>PROCEED_WITHOUT (MR-010): no reading; after a warning of how many days
 *       will not be charged, the leaver's day share is billed to nobody.</li>
 * </ul>
 *
 * <p><b>The bill</b> is made as a draft (reviewed like any bill), then confirmed
 * once and never edited (CR-13). It charges rent for unbilled days up to the
 * vacate date, credits unused prepaid rent, adds the electricity and the ad hoc
 * charges, takes every unpaid bill of the tenancy when it is confirmed (CR-17:
 * those bills lock and their balance moves here), then the unused advance pays
 * what is owed. The deposit never pays it (CR-15); it comes back by refund.
 */
@Slf4j
@Service
public class SettlementService {

    private final MoveOutRepository moveOuts;
    private final MoveOutMeterRepository closedMeters;
    private final MoveOutChargeRepository charges;
    private final TenantPropertyMembershipRepository memberships;
    private final TenantProfileRepository profiles;
    private final PropertyRepository properties;
    private final TenantBillRepository bills;
    private final BillingRunRepository runs;
    private final RoomAssignmentRepository assignments;
    private final RoomRepository rooms;
    private final MeterRepository meters;
    private final MeterRoomCoverageRepository coverage;
    private final MeterReadingRepository readings;
    private final ReadingTaskRepository tasks;
    private final AdvanceLedgerService advanceLedger;
    private final CarryForwardService carryForward;
    private final PaymentRepository payments;
    private final DepositRefundService refundService;
    private final DepositRefundRepository refunds;
    private final AccessGuard guard;
    private final NotificationService notifier;
    private final EntityManager em;

    /** Batch 41 (CR-44): advance credit (set by Spring; null in plain unit tests). */
    private com.renterp.domain.tenantfinance.service.AdvanceCreditLedger creditLedger;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setCreditLedger(com.renterp.domain.tenantfinance.service.AdvanceCreditLedger creditLedger) {
        this.creditLedger = creditLedger;
    }

    public SettlementService(MoveOutRepository moveOuts, MoveOutMeterRepository closedMeters,
                             MoveOutChargeRepository charges, TenantPropertyMembershipRepository memberships,
                             TenantProfileRepository profiles, PropertyRepository properties,
                             TenantBillRepository bills, BillingRunRepository runs,
                             RoomAssignmentRepository assignments, RoomRepository rooms, MeterRepository meters,
                             MeterRoomCoverageRepository coverage, MeterReadingRepository readings,
                             ReadingTaskRepository tasks, AdvanceLedgerService advanceLedger,
                             CarryForwardService carryForward, PaymentRepository payments,
                             DepositRefundService refundService, DepositRefundRepository refunds,
                             AccessGuard guard, NotificationService notifier, EntityManager em) {
        this.moveOuts = moveOuts;
        this.closedMeters = closedMeters;
        this.charges = charges;
        this.memberships = memberships;
        this.profiles = profiles;
        this.properties = properties;
        this.bills = bills;
        this.runs = runs;
        this.assignments = assignments;
        this.rooms = rooms;
        this.meters = meters;
        this.coverage = coverage;
        this.readings = readings;
        this.tasks = tasks;
        this.advanceLedger = advanceLedger;
        this.carryForward = carryForward;
        this.payments = payments;
        this.refundService = refundService;
        this.refunds = refunds;
        this.guard = guard;
        this.notifier = notifier;
        this.em = em;
    }

    // ── View ─────────────────────────────────────────────────────────────────

    @Transactional(readOnly = true)
    public SettlementResponse view(UUID moveOutId) {
        MoveOut mo = moveOuts.findById(moveOutId)
                .orElseThrow(() -> ApiException.notFound("MOVE_OUT_NOT_FOUND", "Move-out not found."));
        return response(mo);
    }

    private SettlementResponse response(MoveOut mo) {
        TenantPropertyMembership m = memberships.findById(mo.getMembershipId()).orElseThrow();
        Property p = properties.findById(mo.getPropertyId()).orElseThrow();
        BigDecimal rate = defaultRate(p);
        Computed c = compute(mo, m, p, rate);
        Optional<TenantBill> bill = liveBill(mo);
        DepositRefundService.Left left = refundService.left(m.getId());
        BigDecimal pending = refunds.findByMembershipIdAndStatus(m.getId(), DepositRefund.Status.PENDING).stream()
                .map(DepositRefund::getAmount).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal balance = bill.filter(b -> b.getStatus() == TenantBill.Status.ISSUED)
                .map(TenantBill::getBalanceDue).orElse(c.total());
        BigDecimal refundable = left.total().add(bill.isPresent() ? BigDecimal.ZERO : c.refundableCredit());
        SettlementResponse.Money money = new SettlementResponse.Money(left.deposit(), left.advance(),
                left.credit(), left.refunded(), refundable, pending, balance,
                refundable.subtract(pending).subtract(balance));
        String openNote = openNote(mo);
        return new SettlementResponse(mo.getId(), m.getId(), tenantName(m), roomNames(mo), pathOf(mo).name(),
                mo.getStatus().name(), mo.getPlannedMoveOutBs(), openNote == null && isLive(mo), openNote,
                p.getElectricityBillingMode() == Property.ElectricityBillingMode.SUB_METERED,
                c.rent().stream().map(r -> new SettlementResponse.RentLine(r.monthBs(), r.days(), r.daysInMonth(),
                        r.amount(), r.credit())).toList(),
                c.meters().stream().map(MeterCalc::line).toList(),
                c.charges().stream().map(x -> new SettlementResponse.ChargeLine(x.getId(), x.getDescription(),
                        x.getAmount())).toList(),
                c.carried(), c.advanceAvailable(), rate,
                new SettlementResponse.Preview(c.rentCharged(), c.electricity(), c.chargesTotal(), c.carried(),
                        c.rentCreditApplied(), c.advanceCredit(), c.total(), c.refundableCredit(),
                        c.notReady() == null, c.notReady(), c.creditUsed(), c.creditLeft()),
                bill.map(b -> new SettlementResponse.Bill(b.getId(), b.getStatus().name(), b.getTotalDue(),
                        b.getAmountPaid(), b.getBalanceDue())).orElse(null),
                money,
                suggestedMoveOutCharge(p, c.charges(), bill.isPresent()));
    }

    /** Batch 42: the property's usual move-out charge, while it is not on the settlement yet. */
    public static BigDecimal suggestedMoveOutCharge(Property p, List<MoveOutCharge> charges, boolean billMade) {
        BigDecimal amount = p.getMoveOutChargeAmount();
        if (billMade || amount == null || amount.signum() <= 0) {
            return null;
        }
        boolean added = charges.stream().anyMatch(x -> MOVE_OUT_CHARGE.equalsIgnoreCase(
                x.getDescription() == null ? "" : x.getDescription().trim()));
        return added ? null : amount;
    }

    /** Batch 42: the name the suggested charge is added under. */
    public static final String MOVE_OUT_CHARGE = "Move-out charge";

    // ── When the settlement opens ────────────────────────────────────────────

    /** Null when the owner can work on the settlement now, else why not. */
    String openNote(MoveOut mo) {
        if (mo.getStatus() == Status.NOTICE_GIVEN) {
            return "Approve the move-out first.";
        }
        if (!isLive(mo)) {
            return null;
        }
        String vacate = mo.getPlannedMoveOutBs();
        return switch (pathOf(mo)) {
            case A -> null;
            case B -> {
                String month = vacate.substring(0, 7);
                boolean sent = runs.findByPropertyIdAndBillingMonthBsAndStatusNot(mo.getPropertyId(), month,
                                BillingRun.Status.CANCELLED)
                        .filter(r -> r.getStatus() == BillingRun.Status.CONFIRMED).isPresent();
                yield sent ? null : "Opens after the " + month + " monthly bill is sent.";
            }
            case C -> mo.getStatus() == Status.VACATED ? null
                    : "Opens after " + vacate + ", when the tenancy ends.";
        };
    }

    private static boolean isLive(MoveOut mo) {
        return mo.getStatus() == Status.APPROVED || mo.getStatus() == Status.VACATED;
    }

    static Path pathOf(MoveOut mo) {
        if (mo.getPath() != null) {
            return mo.getPath();
        }
        // A move-out from before the rebuild (or not approved yet): classified from its notice date.
        return MoveOutRules.classify(mo.getPlannedMoveOutBs(), mo.getNoticeDateBs());
    }

    // ── Meters ───────────────────────────────────────────────────────────────

    @Transactional
    public SettlementResponse setMeter(UUID moveOutId, UUID meterId, SettlementMeterRequest req) {
        // A meter can be closed once the tenancy has ended, even before a Path B
        // settlement opens: the monthly run of that window needs it.
        MoveOut mo = lockWorkable(moveOutId, true);
        TenantPropertyMembership m = memberships.findById(mo.getMembershipId()).orElseThrow();
        Property p = properties.findById(mo.getPropertyId()).orElseThrow();
        Meter meter = leaverMeters(mo, p).stream().filter(x -> x.getId().equals(meterId)).findFirst()
                .orElseThrow(() -> ApiException.badRequest("METER_NOT_LEAVERS",
                        "This meter is not on the tenant's rooms."));
        String from = electricityFrom(m);
        String vacate = mo.getPlannedMoveOutBs();
        MoveOutMeter row = closedMeters.findByMoveOutIdAndMeterId(mo.getId(), meterId)
                .orElseGet(() -> MoveOutMeter.builder().moveOutId(mo.getId()).meterId(meterId).build());
        row.setFromBs(from);
        row.setReadingId(null);
        row.setDays(null);
        switch (req.getMode()) {
            case READING -> {
                Closing closing = closing(mo, meter, p.getBillingDay());
                if (closing.reading() == null) {
                    throw ApiException.conflict("NO_CLOSING_READING", switch (closing.state()) {
                        case "WAITING_APPROVAL" -> "Approve or reject the tenant's closing reading first.";
                        case "WAITING" -> "The closing reading has not been sent yet.";
                        default -> "There is no closing reading. Use Estimate or Proceed without reading.";
                    });
                }
                MeterReading r = closing.reading();
                row.setMode(Mode.READING);
                row.setReadingId(r.getId());
                row.setToBs(r.getReadingDateBs());
                row.setUnits(readingUnits(meter, mo.getMembershipId(), from, r.getReadingDateBs()));
                row.setBasis((pathOf(mo) == Path.C ? "Monthly reading " : "Closing reading ")
                        + r.getReadingValue().stripTrailingZeros().toPlainString() + " on " + r.getReadingDateBs());
            }
            case ESTIMATE -> {
                Estimate e = estimate(m, meter, from, vacate).orElseThrow(() -> ApiException.conflict(
                        "ESTIMATE_NOT_POSSIBLE",
                        "No earlier month to estimate from. Use the reading or Proceed without reading."));
                row.setMode(Mode.ESTIMATE);
                row.setToBs(vacate);
                row.setUnits(e.units());
                row.setBasis(e.basis());
            }
            case PROCEED_WITHOUT -> {
                int days = unchargedDays(from, vacate);
                if (!req.isAcknowledgeUncharged()) {
                    throw ApiException.conflict("PROCEED_WARNING", "Electricity since " + from
                            + " (about " + days + " days) will not be charged. Confirm to proceed without reading.");
                }
                row.setMode(Mode.PROCEED_WITHOUT);
                row.setToBs(vacate);
                row.setUnits(null);
                row.setDays(days);
                row.setBasis("No reading: about " + days + " days not charged");
            }
        }
        closedMeters.save(row);
        log.info("Settlement meter closed - move-out: {}, meter: {}, mode: {}", mo.getId(), meterId, req.getMode());
        return response(mo);
    }

    /**
     * A closing reading that is in (task done, or the Path C monthly reading
     * confirmed) closes its meter by READING unless the owner chose otherwise.
     * Run before generating and before a monthly run that covers the vacate date.
     */
    @Transactional
    public void ensureReadingRows(MoveOut mo) {
        Property p = properties.findById(mo.getPropertyId()).orElseThrow();
        TenantPropertyMembership m = memberships.findById(mo.getMembershipId()).orElseThrow();
        for (Meter meter : leaverMeters(mo, p)) {
            if (closedMeters.findByMoveOutIdAndMeterId(mo.getId(), meter.getId()).isPresent()) {
                continue;
            }
            Closing closing = closing(mo, meter, p.getBillingDay());
            if (closing.reading() == null) {
                continue;
            }
            String from = electricityFrom(m);
            MeterReading r = closing.reading();
            closedMeters.save(MoveOutMeter.builder()
                    .moveOutId(mo.getId())
                    .meterId(meter.getId())
                    .mode(Mode.READING)
                    .fromBs(from)
                    .toBs(r.getReadingDateBs())
                    .readingId(r.getId())
                    .units(readingUnits(meter, mo.getMembershipId(), from, r.getReadingDateBs()))
                    .basis((pathOf(mo) == Path.C ? "Monthly reading " : "Closing reading ")
                            + r.getReadingValue().stripTrailingZeros().toPlainString() + " on " + r.getReadingDateBs())
                    .build());
        }
    }

    /** True when every meter on the leaver's rooms is closed (or closable by its reading). */
    @Transactional
    public boolean metersClosed(MoveOut mo) {
        ensureReadingRows(mo);
        Property p = properties.findById(mo.getPropertyId()).orElseThrow();
        for (Meter meter : leaverMeters(mo, p)) {
            if (closedMeters.findByMoveOutIdAndMeterId(mo.getId(), meter.getId()).isEmpty()) {
                return false;
            }
        }
        return true;
    }

    // ── Ad hoc charges (CR-48) ───────────────────────────────────────────────

    @Transactional
    public SettlementResponse addCharge(UUID moveOutId, SettlementChargeRequest req) {
        MoveOut mo = lockWorkable(moveOutId);
        charges.save(MoveOutCharge.builder()
                .moveOutId(mo.getId())
                .description(req.getDescription().trim())
                .amount(req.getAmount().setScale(2, RoundingMode.HALF_UP))
                .createdBy(guard.requireUser().userId())
                .build());
        return response(mo);
    }

    @Transactional
    public SettlementResponse removeCharge(UUID moveOutId, UUID chargeId) {
        MoveOut mo = lockWorkable(moveOutId);
        MoveOutCharge c = charges.findById(chargeId).filter(x -> x.getMoveOutId().equals(mo.getId()))
                .orElseThrow(() -> ApiException.notFound("CHARGE_NOT_FOUND", "Charge not found."));
        charges.delete(c);
        return response(mo);
    }

    // ── The settlement bill ──────────────────────────────────────────────────

    /** Makes the settlement bill as a draft for review. */
    @Transactional
    public SettlementResponse generate(UUID moveOutId, GenerateSettlementRequest req) {
        MoveOut mo = lockWorkable(moveOutId);
        TenantPropertyMembership m = memberships.findById(mo.getMembershipId()).orElseThrow();
        Property p = properties.findById(mo.getPropertyId()).orElseThrow();
        if (payments.existsByMembershipIdAndStatus(m.getId(), Payment.Status.PENDING)) {
            throw ApiException.conflict("PENDING_PAYMENTS",
                    "Approve or reject the tenant's waiting payment before making the settlement bill.");
        }
        if (creditLedger != null && creditLedger.pending(m.getId())) {
            throw ApiException.conflict("CREDIT_PENDING",
                    "Approve or reject the tenant's waiting advance before making the settlement bill.");
        }
        Optional<TenantBill> draftMonthly = bills.findByMembershipIdAndStatusNot(m.getId(), TenantBill.Status.CANCELLED)
                .stream().filter(b -> b.getStatus() == TenantBill.Status.DRAFT && !b.isSettlement()).findFirst();
        if (draftMonthly.isPresent()) {
            throw ApiException.conflict("MONTHLY_DRAFT", "The " + draftMonthly.get().getBillingMonthBs()
                    + " bills are still a draft. Send or cancel them first.");
        }
        ensureReadingRows(mo);
        BigDecimal rate = req != null && req.getElectricityRatePerUnit() != null ? req.getElectricityRatePerUnit()
                : defaultRate(p);
        Computed c = compute(mo, m, p, rate);
        if (c.notReady() != null) {
            throw ApiException.conflict("SETTLEMENT_NOT_READY", c.notReady());
        }
        String today = BsCalendar.today();
        String vacate = mo.getPlannedMoveOutBs();
        List<BillLineItem> items = new ArrayList<>();
        for (MoveOutRules.RentLine r : c.rent()) {
            if (r.credit()) {
                items.add(new BillLineItem("Unused rent credited (" + r.monthBs() + ")", "ADJUSTMENT",
                        BigDecimal.valueOf(r.days()), null, r.amount().negate(),
                        r.days() + " of " + r.daysInMonth() + " days after " + vacate));
            } else {
                items.add(new BillLineItem("Rent (" + r.monthBs() + ")", "RENT", BigDecimal.valueOf(r.days()), null,
                        r.amount(), r.days() + " of " + r.daysInMonth() + " days"));
            }
        }
        for (MeterCalc mc : c.meters()) {
            items.add(new BillLineItem("Electricity - " + mc.meter().getLabel(), "ELECTRICITY", mc.units(),
                    mc.units() == null ? null : rate, mc.amount(), mc.basis()));
        }
        for (MoveOutCharge x : c.charges()) {
            items.add(new BillLineItem(x.getDescription(), "CHARGE", null, null, x.getAmount(), null));
        }
        BigDecimal rentRefundable = c.refundableCredit().subtract(c.creditLeft());
        if (rentRefundable.signum() > 0) {
            items.add(new BillLineItem("Rent credit beyond this bill", "ADJUSTMENT", null, null,
                    rentRefundable, "refunded with the deposit"));
        }
        // Batch 41 (CR-44): advance credit pays the settlement bill; what is left is refunded.
        BigDecimal creditAll = c.creditUsed().add(c.creditLeft());
        if (creditAll.signum() > 0) {
            items.add(new BillLineItem("Advance credit", "CREDIT", null, null, creditAll.negate(), null));
        }
        if (c.creditLeft().signum() > 0) {
            items.add(new BillLineItem("Advance credit left", "CREDIT", null, null, c.creditLeft(),
                    "refunded with the deposit"));
        }
        List<CarryForwardService.Carry> carried = carryForward.preview(m.getId(), CarryForwardService.ALL_MONTHS);
        items.addAll(CarryForwardService.lines(carried));
        if (c.advanceCredit().signum() > 0) {
            items.add(new BillLineItem("Advance used", "ADVANCE", null, null, c.advanceCredit().negate(),
                    "unused advance rent"));
        }
        BigDecimal subtotal = c.rentCharged().add(c.electricity()).add(c.chargesTotal());
        TenantBill bill = bills.saveAndFlush(TenantBill.builder()
                .billingRunId(null)
                .settlement(true)
                .moveOutId(mo.getId())
                .propertyId(mo.getPropertyId())
                .membershipId(m.getId())
                .billingMonthBs(vacate.substring(0, 7))
                .periodStartBs(BsCalendar.monthStart(vacate))
                .periodEndBs(vacate)
                .daysOccupied((int) BsCalendar.inclusiveDays(BsCalendar.monthStart(vacate), vacate))
                .daysInPeriod((int) BsCalendar.inclusiveDays(BsCalendar.monthStart(vacate), BsCalendar.monthEnd(vacate)))
                .prorated(true)
                .rentAmount(c.rentCharged())
                .electricityAmount(c.electricity())
                .waterAmount(zero())
                .chargesAmount(c.chargesTotal())
                .penaltyAmount(zero())
                .adjustmentsAmount(c.rentCreditApplied().negate())
                .advanceAppliedAmount(c.advanceCredit())
                .creditAppliedAmount(c.creditUsed())
                .creditToRefundAmount(c.creditLeft())
                .finalBill(false)
                .previousBalance(zero())
                .carriedInAmount(CarryForwardService.sum(carried))
                .subtotal(subtotal)
                .tdsAmount(zero())
                .roundingAdjustment(zero())
                .totalDue(c.total())
                .amountPaid(zero())
                .balanceDue(c.total())
                .paymentStatus(c.total().signum() == 0 ? TenantBill.PaymentStatus.PAID : TenantBill.PaymentStatus.UNPAID)
                .lineItems(items)
                .status(TenantBill.Status.DRAFT)
                .generatedAtBs(today)
                .gracePeriodDays(p.getGracePeriodDays())
                .dueDateBs(BsCalendar.addDays(today, p.getGracePeriodDays()))
                .build());
        mo.setSettlementBillId(bill.getId());
        mo.setRentCharged(c.rentCharged());
        mo.setRentCredited(c.rentCreditApplied());
        mo.setAdvanceCredited(c.advanceCredit());
        mo.setRefundableCredit(c.refundableCredit());
        moveOuts.save(mo);
        log.info("Settlement bill drafted - move-out: {}, bill: {}, total: {}", mo.getId(), bill.getId(), c.total());
        return response(mo);
    }

    /** Throws the draft away so the owner can change something and make it again. */
    @Transactional
    public SettlementResponse discard(UUID moveOutId) {
        MoveOut mo = lockMoveOut(moveOutId);
        TenantBill bill = liveBill(mo).filter(b -> b.getStatus() == TenantBill.Status.DRAFT)
                .orElseThrow(() -> ApiException.conflict("NO_DRAFT", "There is no draft settlement bill."));
        cancelDraft(mo, bill);
        return response(mo);
    }

    /** Package use: a cancelled or replaced move-out drops its draft bill. */
    void cancelDraft(MoveOut mo, TenantBill bill) {
        bill.setStatus(TenantBill.Status.CANCELLED);
        bills.save(bill);
        mo.setSettlementBillId(null);
        mo.setRentCharged(null);
        mo.setRentCredited(null);
        mo.setAdvanceCredited(null);
        mo.setRefundableCredit(null);
        moveOuts.save(mo);
    }

    /**
     * Sends the settlement bill: issued once, never edited (CR-13). The
     * tenancy's unpaid bills lock and their balance moves onto it (CR-17).
     */
    @Transactional
    public SettlementResponse confirm(UUID moveOutId) {
        AuthUser user = guard.requireUser();
        MoveOut mo = lockMoveOut(moveOutId);
        TenantBill bill = liveBill(mo).filter(b -> b.getStatus() == TenantBill.Status.DRAFT)
                .orElseThrow(() -> ApiException.conflict("NO_DRAFT", "Make the settlement bill first."));
        if (payments.existsByMembershipIdAndStatus(mo.getMembershipId(), Payment.Status.PENDING)) {
            throw ApiException.conflict("PENDING_PAYMENTS",
                    "Approve or reject the tenant's waiting payment before sending the settlement bill.");
        }
        BigDecimal previewed = bill.getCarriedInAmount() == null ? zero() : bill.getCarriedInAmount();
        carryForward.carryInto(bill, CarryForwardService.ALL_MONTHS);
        if (bill.getCarriedInAmount().compareTo(previewed.setScale(2, RoundingMode.HALF_UP)) != 0) {
            throw ApiException.conflict("SETTLEMENT_CHANGED",
                    "The tenant's unpaid balance changed since the draft. Discard it and make the settlement bill again.");
        }
        bill.setStatus(TenantBill.Status.ISSUED);
        if (bill.getBalanceDue().signum() == 0) {
            bill.setPaymentStatus(TenantBill.PaymentStatus.PAID);
        }
        bills.save(bill);
        mo.setStatus(Status.SETTLED);
        mo.setSettledAt(Instant.now());
        mo.setSettledBy(user.userId());
        mo.setMovedOutBs(mo.getPlannedMoveOutBs());
        moveOuts.save(mo);
        log.info("Settlement bill sent - move-out: {}, bill: {}, total: {}", mo.getId(), bill.getId(),
                bill.getTotalDue());
        notifier.toTenant(mo.getMembershipId(), Notification.Type.BILL_ISSUED,
                "Settlement bill · " + NotificationService.rs(bill.getTotalDue()), "BILL", bill.getId());
        return response(mo);
    }

    // ── The calculation ──────────────────────────────────────────────────────

    record Closing(String state, MeterReading reading, UUID taskId) {}

    record Estimate(BigDecimal units, String basis) {}

    record MeterCalc(Meter meter, Mode mode, String fromBs, String toBs, BigDecimal units, BigDecimal amount,
                     String basis, Closing closing, Estimate estimate, int unchargedDays) {
        SettlementResponse.MeterLine line() {
            return new SettlementResponse.MeterLine(meter.getId(), meter.getLabel(),
                    mode == null ? null : mode.name(), fromBs, toBs, units, amount, basis, closing.state(),
                    closing.reading() == null ? null : closing.reading().getReadingValue(),
                    closing.reading() == null ? null : closing.reading().getReadingDateBs(), closing.taskId(),
                    estimate == null ? null : estimate.units(), estimate == null ? null : estimate.basis(),
                    unchargedDays);
        }
    }

    record Computed(List<MoveOutRules.RentLine> rent, List<MeterCalc> meters, List<MoveOutCharge> charges,
                    BigDecimal rentCharged, BigDecimal rentCreditApplied, BigDecimal electricity,
                    BigDecimal chargesTotal, BigDecimal carried, BigDecimal advanceAvailable,
                    BigDecimal advanceCredit, BigDecimal refundableCredit, BigDecimal total, String notReady,
                    BigDecimal creditUsed, BigDecimal creditLeft) {}

    private Computed compute(MoveOut mo, TenantPropertyMembership m, Property p, BigDecimal rate) {
        String vacate = mo.getPlannedMoveOutBs();
        List<MoveOutRules.RentLine> rent = MoveOutRules.rent(billedRents(m), m.getStartedAtBs(), vacate,
                monthlyRent(mo));
        String notReady = openNote(mo);
        String from = electricityFrom(m);
        List<MeterCalc> meterCalcs = new ArrayList<>();
        for (Meter meter : leaverMeters(mo, p)) {
            Closing closing = closing(mo, meter, p.getBillingDay());
            Estimate estimate = estimate(m, meter, from, vacate).orElse(null);
            int uncharged = unchargedDays(from, vacate);
            Optional<MoveOutMeter> row = closedMeters.findByMoveOutIdAndMeterId(mo.getId(), meter.getId());
            Mode mode = row.map(MoveOutMeter::getMode).orElse(closing.reading() != null ? Mode.READING : null);
            BigDecimal units = null;
            String basis = null;
            String to = vacate;
            if (row.isPresent()) {
                units = row.get().getUnits();
                basis = row.get().getBasis();
                to = row.get().getToBs();
            } else if (mode == Mode.READING) {
                units = readingUnits(meter, mo.getMembershipId(), from, closing.reading().getReadingDateBs());
                to = closing.reading().getReadingDateBs();
                basis = (pathOf(mo) == Path.C ? "Monthly reading " : "Closing reading ")
                        + closing.reading().getReadingValue().stripTrailingZeros().toPlainString()
                        + " on " + to;
            }
            BigDecimal amount = null;
            if (mode == Mode.PROCEED_WITHOUT) {
                amount = zero();
            } else if (units != null && rate != null) {
                amount = units.multiply(rate).setScale(2, RoundingMode.HALF_UP);
            }
            if (mode == null && notReady == null) {
                notReady = "Close the meter " + meter.getLabel()
                        + ": use the closing reading, Estimate, or Proceed without reading.";
            }
            if (units != null && units.signum() > 0 && rate == null && notReady == null) {
                notReady = "Enter the electricity rate per unit.";
            }
            meterCalcs.add(new MeterCalc(meter, mode, from, to, units, amount, basis, closing, estimate, uncharged));
        }
        List<MoveOutCharge> adhoc = charges.findByMoveOutIdOrderByCreatedAtAsc(mo.getId());
        BigDecimal rentCharged = sum(rent.stream().filter(r -> !r.credit()).map(MoveOutRules.RentLine::amount).toList());
        BigDecimal rentCredit = sum(rent.stream().filter(MoveOutRules.RentLine::credit)
                .map(MoveOutRules.RentLine::amount).toList());
        BigDecimal elec = sum(meterCalcs.stream().map(MeterCalc::amount).filter(java.util.Objects::nonNull).toList());
        BigDecimal adhocTotal = sum(adhoc.stream().map(MoveOutCharge::getAmount).toList());
        BigDecimal carried = CarryForwardService.sum(carryForward.preview(m.getId(), CarryForwardService.ALL_MONTHS));
        BigDecimal advance = advanceLedger.available(m.getId()).max(zero());
        Optional<TenantBill> live = liveBill(mo);
        if (live.isPresent()) {
            // The bill already used the advance; show what it recorded.
            advance = advance.add(live.get().getAdvanceAppliedAmount() == null ? zero()
                    : live.get().getAdvanceAppliedAmount());
        }
        BigDecimal due = rentCharged.add(elec).add(adhocTotal).add(carried).subtract(rentCredit);
        BigDecimal refundableCredit = zero();
        BigDecimal creditApplied = rentCredit;
        if (due.signum() < 0) {
            refundableCredit = due.negate();
            creditApplied = rentCredit.subtract(refundableCredit);
            due = zero();
        }
        // Batch 41 (CR-44): advance credit pays first; what is left is refunded with the deposit.
        BigDecimal credit = creditLedger == null ? zero() : creditLedger.available(m.getId());
        if (live.isPresent()) {
            credit = credit.add(live.get().creditUsed());
        }
        BigDecimal creditUsed = credit.min(due).setScale(2, RoundingMode.HALF_UP);
        BigDecimal creditLeft = credit.subtract(creditUsed).setScale(2, RoundingMode.HALF_UP);
        due = due.subtract(creditUsed);
        refundableCredit = refundableCredit.add(creditLeft);
        BigDecimal advanceCredit = advance.min(due);
        BigDecimal total = due.subtract(advanceCredit).setScale(2, RoundingMode.HALF_UP);
        return new Computed(rent, meterCalcs, adhoc, rentCharged, creditApplied, elec, adhocTotal, carried, advance,
                advanceCredit, refundableCredit, total, notReady, creditUsed, creditLeft);
    }

    /** The live monthly bills with rent, as the days each charged rent for. */
    private List<MoveOutRules.BilledRent> billedRents(TenantPropertyMembership m) {
        List<MoveOutRules.BilledRent> out = new ArrayList<>();
        for (TenantBill b : bills.findByMembershipIdAndStatusNot(m.getId(), TenantBill.Status.CANCELLED)) {
            if (b.isSettlement() || b.getBillingRunId() == null || b.getSupersededByBillId() != null
                    || b.getRentAmount() == null || b.getRentAmount().signum() <= 0 || b.getDaysOccupied() <= 0) {
                continue;
            }
            String occStart = m.getStartedAtBs() != null && m.getStartedAtBs().compareTo(b.getPeriodStartBs()) > 0
                    ? m.getStartedAtBs() : b.getPeriodStartBs();
            String occEnd = BsCalendar.addDays(occStart, b.getDaysOccupied() - 1);
            out.add(new MoveOutRules.BilledRent(b.getBillingMonthBs(), occStart, occEnd, b.getRentAmount()));
        }
        return out;
    }

    /** The rent of the rooms the tenant had on the vacate date. */
    private BigDecimal monthlyRent(MoveOut mo) {
        return roomsOnVacateDate(mo).stream().map(RoomAssignment::getMonthlyRent)
                .filter(java.util.Objects::nonNull).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private List<RoomAssignment> roomsOnVacateDate(MoveOut mo) {
        String d = mo.getPlannedMoveOutBs();
        return assignments.findByMembershipIdOrderByEffectiveFromBsAsc(mo.getMembershipId()).stream()
                .filter(a -> a.getEffectiveFromBs().compareTo(d) <= 0
                        && (a.getEffectiveToBs() == null || a.getEffectiveToBs().compareTo(d) >= 0))
                .toList();
    }

    /** Sub-meters (tenant supply) with a room the tenant had on the vacate date. */
    List<Meter> leaverMeters(MoveOut mo, Property p) {
        if (p.getElectricityBillingMode() != Property.ElectricityBillingMode.SUB_METERED) {
            return List.of();
        }
        Set<UUID> leaverRooms = roomsOnVacateDate(mo).stream().map(RoomAssignment::getRoomId)
                .collect(Collectors.toSet());
        return meters.findByPropertyIdAndMeterPurposeAndActiveTrue(p.getId(), Meter.MeterPurpose.ELECTRICITY).stream()
                .filter(x -> x.getMeterType() == MeterType.TENANT_SUPPLY)
                .filter(x -> meterRooms(x, mo.getPlannedMoveOutBs()).stream().anyMatch(leaverRooms::contains))
                .sorted(Comparator.comparing(Meter::getLabel))
                .toList();
    }

    private Set<UUID> meterRooms(Meter meter, String asOf) {
        return coverage.findActiveAsOf(meter.getId(), asOf).stream().map(MeterRoomCoverage::getRoomId)
                .collect(Collectors.toSet());
    }

    /** Where the leaver's unbilled electricity starts: the end of the reading window their last bill covered. */
    String electricityFrom(TenantPropertyMembership m) {
        return bills.findByMembershipIdAndStatusNot(m.getId(), TenantBill.Status.CANCELLED).stream()
                .filter(b -> !b.isSettlement() && b.getBillingRunId() != null && b.getSupersededByBillId() == null)
                .max(Comparator.comparing(TenantBill::getBillingMonthBs))
                .flatMap(b -> runs.findById(b.getBillingRunId()))
                .map(r -> r.getElectricityToBs() != null ? r.getElectricityToBs() : r.getPeriodEndBs())
                .orElse(m.getStartedAtBs());
    }

    private static int unchargedDays(String from, String vacate) {
        return (int) Math.max(0, BsCalendar.daysBetween(from, vacate));
    }

    /**
     * The reading that closes this meter: Path A/B the closing task's;
     * Path C the monthly reading of the period the vacate date falls in.
     */
    Closing closing(MoveOut mo, Meter meter, int billingDay) {
        String vacate = mo.getPlannedMoveOutBs();
        if (pathOf(mo) == Path.C) {
            String[] w = BsCalendar.readingWindowOf(vacate, billingDay);
            Optional<MeterReading> monthly = readings.findConsumptionInWindow(meter.getId(), w[0], w[1]).stream()
                    .filter(r -> r.getReadingType() == ReadingType.BILLING_RUN)
                    .reduce((a, b) -> b);
            if (monthly.isPresent()) {
                return new Closing("DONE", monthly.get(), null);
            }
            boolean pending = em.createQuery("""
                    select count(r) from MeterReading r where r.meterId = :m and r.status = :pending
                      and r.readingType = :type and r.readingDateBs > :from and r.readingDateBs <= :to
                    """, Long.class)
                    .setParameter("m", meter.getId()).setParameter("pending", ReadingStatus.PENDING)
                    .setParameter("type", ReadingType.BILLING_RUN)
                    .setParameter("from", w[0]).setParameter("to", w[1]).getSingleResult() > 0;
            return new Closing(pending ? "WAITING_APPROVAL" : "WAITING", null, null);
        }
        Optional<ReadingTask> task = tasks.findFirstByMeterIdAndKindInAndMoveInBsAndStatusIn(meter.getId(),
                ReadingTask.MOVE_DAY, vacate, EnumSet.of(ReadingTask.Status.DONE));
        if (task.isPresent() && task.get().getReadingId() != null) {
            Optional<MeterReading> r = readings.findById(task.get().getReadingId())
                    .filter(x -> x.getStatus() == ReadingStatus.CONFIRMED);
            if (r.isPresent()) {
                return new Closing("DONE", r.get(), task.get().getId());
            }
        }
        Optional<ReadingTask> live = tasks.findFirstByMeterIdAndKindInAndMoveInBsAndStatusIn(meter.getId(),
                ReadingTask.MOVE_DAY, vacate, ReadingTask.LIVE);
        if (live.isPresent()) {
            return new Closing(live.get().getStatus() == ReadingTask.Status.LOCKED ? "WAITING_APPROVAL" : "WAITING",
                    null, live.get().getId());
        }
        return new Closing("NONE", null, null);
    }

    /**
     * The leaver's units up to a reading: every stretch between confirmed
     * readings in {@code (fromBs, cutBs]} split among the tenancies on the
     * meter's rooms day by day (batch 39, the same rule the monthly
     * bills use, so the leaver's part and the stayers' parts add up to the
     * stretch and nothing is billed twice).
     */
    BigDecimal readingUnits(Meter meter, UUID leaver, String fromBs, String cutBs) {
        BigDecimal total = BigDecimal.ZERO;
        String prev = fromBs;
        for (MeterReading r : readings.findConsumptionInWindow(meter.getId(), fromBs, cutBs)) {
            String to = r.getReadingDateBs();
            Set<UUID> rooms = meterRooms(meter, to);
            List<com.renterp.domain.billing.service.StretchAllocator.Presence> here = rooms.isEmpty() ? List.of()
                    : em.createQuery("""
                            select a from RoomAssignment a where a.roomId in :rooms
                              and a.effectiveFromBs < :to and (a.effectiveToBs is null or a.effectiveToBs > :from)
                            """, com.renterp.domain.tenancy.entity.RoomAssignment.class)
                    .setParameter("rooms", rooms).setParameter("from", prev).setParameter("to", to)
                    .getResultStream()
                    .map(a -> new com.renterp.domain.billing.service.StretchAllocator.Presence(a.getMembershipId(),
                            a.getEffectiveFromBs(), a.getEffectiveToBs()))
                    .toList();
            Map<UUID, BigDecimal> shares = com.renterp.domain.billing.service.StretchAllocator
                    .split(r.getConsumption(), prev, to, here).units();
            // Nobody on record (rooms not on the meter then): the leaver's own reading.
            total = total.add(shares.isEmpty() ? r.getConsumption() : shares.getOrDefault(leaver, BigDecimal.ZERO));
            prev = to;
        }
        return total.setScale(2, RoundingMode.HALF_UP);
    }

    /** Tenancies with one of the meter's rooms at some point in {@code (fromBs, toBs]}. */
    private long presentCount(Set<UUID> meterRooms, String fromBs, String toBs) {
        if (meterRooms.isEmpty()) {
            return 1;
        }
        return em.createQuery("""
                select count(distinct a.membershipId) from RoomAssignment a
                where a.roomId in :rooms and a.effectiveFromBs <= :to
                  and (a.effectiveToBs is null or a.effectiveToBs > :from)
                """, Long.class)
                .setParameter("rooms", meterRooms).setParameter("from", fromBs).setParameter("to", toBs)
                .getSingleResult();
    }

    /**
     * CR-49: one estimate of the leaver's units: their average daily share of
     * the meter over their last two billed months (else the last one), times
     * the days from their last bill to the vacate date. Empty when no billed
     * month had a reading of this meter.
     */
    Optional<Estimate> estimate(TenantPropertyMembership m, Meter meter, String fromBs, String vacateBs) {
        List<BillingRun> lastRuns = bills.findByMembershipIdAndStatusNot(m.getId(), TenantBill.Status.CANCELLED).stream()
                .filter(b -> !b.isSettlement() && b.getBillingRunId() != null && b.getSupersededByBillId() == null)
                .sorted(Comparator.comparing(TenantBill::getBillingMonthBs).reversed())
                .map(b -> runs.findById(b.getBillingRunId()).orElse(null))
                .filter(r -> r != null && r.getElectricityFromBs() != null && r.getElectricityToBs() != null)
                .limit(2).toList();
        Set<UUID> rooms = meterRooms(meter, vacateBs);
        BigDecimal units = BigDecimal.ZERO;
        long days = 0;
        List<String> months = new ArrayList<>();
        for (BillingRun r : lastRuns) {
            List<MeterReading> in = readings.findConsumptionInWindow(meter.getId(), r.getElectricityFromBs(),
                    r.getElectricityToBs());
            if (in.isEmpty()) {
                continue;
            }
            BigDecimal meterUnits = in.stream().map(MeterReading::getConsumption).reduce(BigDecimal.ZERO, BigDecimal::add);
            long present = presentCount(rooms, r.getElectricityFromBs(), r.getElectricityToBs());
            units = units.add(meterUnits.divide(BigDecimal.valueOf(Math.max(1, present)), 4, RoundingMode.HALF_UP));
            days += Math.max(1, BsCalendar.daysBetween(r.getElectricityFromBs(), r.getElectricityToBs()));
            months.add(r.getBillingMonthBs());
        }
        if (months.isEmpty()) {
            return Optional.empty();
        }
        BigDecimal perDay = units.divide(BigDecimal.valueOf(days), 4, RoundingMode.HALF_UP);
        int stretch = unchargedDays(fromBs, vacateBs);
        BigDecimal estimate = perDay.multiply(BigDecimal.valueOf(stretch)).setScale(1, RoundingMode.HALF_UP);
        String basis = (months.size() == 2 ? "2-month average (" + months.get(1) + ", " + months.get(0) + ")"
                : "Last month (" + months.get(0) + ")") + ": "
                + perDay.setScale(1, RoundingMode.HALF_UP).toPlainString() + " units a day × " + stretch + " days";
        return Optional.of(new Estimate(estimate, basis));
    }

    /**
     * The rate on the property's last sent monthly bill (a sub-meter line), else
     * the last blended rate; null when there is none (the owner enters it).
     */
    BigDecimal defaultRate(Property p) {
        List<TenantBill> recent = em.createQuery("""
                select b from TenantBill b where b.propertyId = :p and b.status = :issued
                  and b.billingRunId is not null order by b.billingMonthBs desc, b.createdAt desc
                """, TenantBill.class)
                .setParameter("p", p.getId()).setParameter("issued", TenantBill.Status.ISSUED)
                .setMaxResults(20).getResultList();
        for (TenantBill b : recent) {
            for (BillLineItem l : b.getLineItems()) {
                if ("ELECTRICITY".equals(l.getType()) && l.getRate() != null && l.getRate().signum() > 0) {
                    return l.getRate();
                }
            }
        }
        return runs.findFirstByPropertyIdAndStatusNotAndPeriodStartBsLessThanOrderByPeriodStartBsDesc(p.getId(),
                        BillingRun.Status.CANCELLED, "9999-99-99")
                .map(BillingRun::getNeaBlendedRate).orElse(null);
    }

    // ── Helpers ──────────────────────────────────────────────────────────────

    Optional<TenantBill> liveBill(MoveOut mo) {
        if (mo.getSettlementBillId() == null) {
            return Optional.empty();
        }
        return bills.findById(mo.getSettlementBillId()).filter(b -> b.getStatus() != TenantBill.Status.CANCELLED);
    }

    /** Locked, live, open, and no bill made yet. */
    private MoveOut lockWorkable(UUID moveOutId) {
        return lockWorkable(moveOutId, false);
    }

    private MoveOut lockWorkable(UUID moveOutId, boolean meterOnly) {
        MoveOut mo = lockMoveOut(moveOutId);
        if (!isLive(mo)) {
            throw ApiException.conflict("MOVE_OUT_CLOSED", "This move-out is " + mo.getStatus().name().toLowerCase()
                    + ".");
        }
        String note = openNote(mo);
        if (note != null && !(meterOnly && mo.getStatus() == Status.VACATED)) {
            throw ApiException.conflict("SETTLEMENT_NOT_OPEN", note);
        }
        if (liveBill(mo).isPresent()) {
            throw ApiException.conflict("SETTLEMENT_GENERATED",
                    "The settlement bill is already made. Discard the draft to change it.");
        }
        return mo;
    }

    private MoveOut lockMoveOut(UUID moveOutId) {
        return moveOuts.findByIdForUpdate(moveOutId)
                .orElseThrow(() -> ApiException.notFound("MOVE_OUT_NOT_FOUND", "Move-out not found."));
    }

    private String tenantName(TenantPropertyMembership m) {
        return profiles.findById(m.getTenantProfileId()).map(p -> p.getFullName()).orElse("");
    }

    private String roomNames(MoveOut mo) {
        return rooms.findAllById(roomsOnVacateDate(mo).stream().map(RoomAssignment::getRoomId).toList()).stream()
                .map(Room::getName).sorted().collect(Collectors.joining(", "));
    }

    private static BigDecimal sum(List<BigDecimal> values) {
        return values.stream().reduce(BigDecimal.ZERO, BigDecimal::add).setScale(2, RoundingMode.HALF_UP);
    }

    private static BigDecimal zero() {
        return BigDecimal.ZERO.setScale(2);
    }
}
