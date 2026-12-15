package com.renterp.domain.billing.service;

import com.renterp.common.exception.InvalidOperationException;
import com.renterp.common.exception.ResourceNotFoundException;
import com.renterp.domain.billing.dto.CreateBillingRunRequest;
import com.renterp.domain.billing.entity.TariffVersion;
import com.renterp.domain.billing.repository.TariffVersionRepository;
import com.renterp.domain.meter.entity.Meter;
import com.renterp.domain.meter.entity.Meter.MeterType;
import com.renterp.domain.meter.entity.MeterRoomCoverage;
import com.renterp.domain.meter.repository.MeterRepository;
import com.renterp.domain.meter.repository.MeterRoomCoverageRepository;
import com.renterp.domain.meterreading.entity.MeterReading;
import com.renterp.domain.meterreading.repository.MeterReadingRepository;
import com.renterp.domain.property.entity.Property;
import com.renterp.domain.property.entity.Property.NeaTariffMode;
import com.renterp.domain.property.entity.Property.OverageAction;
import com.renterp.domain.property.entity.Property.RoundingMethod;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * SUB_METERED electricity (Billing pass 2). Computes per-tenant electricity from confirmed
 * meter readings — units × rate — where the rate is either the landlord's flat per-unit
 * price (FLAT_RATE) or the NEA blended rate derived from the main meter and the tariff
 * slab table (BLENDED_RATE, §6.3 / B-series NEA compliance). Also computes the M17 overage
 * comparison (Σ sub-meters vs main meter).
 *
 * <p>Consumption window is half-open {@code (periodStartBs, periodEndBs]}: the opening reading
 * dated on the period start (its consumption belongs to the prior period) is excluded; the
 * closing reading dated on the period end is included. Units for a meter = Σ of the
 * confirmed, consumption-bearing readings in that window (deltas already handle rollover per
 * reading — M1).
 *
 * <p>Payer resolution (batch 39, CR-61): every confirmed reading cuts a sub-meter into
 * stretches; each stretch is split day by day among the tenancies that lived in the meter's
 * rooms then (room assignments, so a room change or a move-out mid-month counts), see
 * {@link StretchAllocator}. A stretch nobody lived in is billed to nobody (M14); a leaver's
 * part was billed on their settlement bill. Units still count toward the overage total.
 */
@Service
public class ElectricityEngine {

    private static final Logger log = LogManager.getLogger(ElectricityEngine.class);
    private static final int RATE_SCALE = 4;

    private final MeterRepository meterRepository;
    private final MeterReadingRepository readingRepository;
    private final com.renterp.domain.meterreading.repository.MeterReadingSkipRepository skips;
    private final MeterRoomCoverageRepository coverageRepository;
    private final TariffVersionRepository tariffRepository;
    private final com.renterp.domain.meter.repository.InfrastructureMeterScopeRepository scopeRepository;

    public ElectricityEngine(MeterRepository meterRepository,
                             MeterReadingRepository readingRepository,
                             MeterRoomCoverageRepository coverageRepository,
                             TariffVersionRepository tariffRepository,
                             com.renterp.domain.meter.repository.InfrastructureMeterScopeRepository scopeRepository,
                             com.renterp.domain.meterreading.repository.MeterReadingSkipRepository skips) {
        this.skips = skips;
        this.scopeRepository = scopeRepository;
        this.meterRepository = meterRepository;
        this.readingRepository = readingRepository;
        this.coverageRepository = coverageRepository;
        this.tariffRepository = tariffRepository;
    }

    /** Batch 38: how leavers closed their meters (set by Spring; null in plain unit tests). */
    private com.renterp.domain.moveout.repository.MoveOutMeterRepository moveOutMeters;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setMoveOutMeters(com.renterp.domain.moveout.repository.MoveOutMeterRepository moveOutMeters) {
        this.moveOutMeters = moveOutMeters;
    }

    /** Batch 39: who lived in which room when (set by Spring; null in plain unit tests). */
    private com.renterp.domain.tenancy.repository.RoomAssignmentRepository assignments;
    private com.renterp.domain.meterreading.repository.ReadingTaskRepository readingTasks;
    private com.renterp.domain.moveout.repository.MoveOutRepository moveOuts;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setAssignments(com.renterp.domain.tenancy.repository.RoomAssignmentRepository assignments) {
        this.assignments = assignments;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setReadingTasks(com.renterp.domain.meterreading.repository.ReadingTaskRepository readingTasks) {
        this.readingTasks = readingTasks;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setMoveOuts(com.renterp.domain.moveout.repository.MoveOutRepository moveOuts) {
        this.moveOuts = moveOuts;
    }

    /** Full NEA reconciliation snapshot for a BLENDED_RATE run (null for FLAT_RATE). */
    public record NeaSnapshot(UUID tariffVersionId, BigDecimal totalUnits, BigDecimal energyCost,
                              BigDecimal demandCharge, BigDecimal vatAmount, BigDecimal totalBill,
                              BigDecimal blendedRate) {}

    /** M17 overage comparison. commonUnits = max(0, main − Σsub). */
    public record OverageOutcome(BigDecimal mainUnits, BigDecimal subUnitsTotal, BigDecimal commonUnits,
                                 BigDecimal thresholdPercent, boolean overThreshold) {}

    /**
     * One billable tenancy as the engine needs it (M1 / M2): when it started
     * in the period, its day window, split weight, room count and floors.
     */
    public record MemberInfo(UUID membershipId, String occStartBs, int startDay, int endDay, int daysOccupied,
                             BigDecimal weight, int rooms, java.util.Set<UUID> floorIds) {}

    /** M2: MAIN_METER_ONLY total from the main meter (and the NEA snapshot when blended). */
    public record MainMeterTotal(BigDecimal units, BigDecimal amount, NeaSnapshot nea) {}

    public record SubMeteredResult(Map<UUID, BigDecimal> amountByMembership,
                                   Map<UUID, String> noteByMembership,
                                   NeaSnapshot nea,
                                   OverageOutcome overage,
                                   Map<UUID, List<ElecPart>> partsByMembership) {

        public SubMeteredResult(Map<UUID, BigDecimal> amountByMembership, Map<UUID, String> noteByMembership,
                                NeaSnapshot nea, OverageOutcome overage) {
            this(amountByMembership, noteByMembership, nea, overage, Map.of());
        }
    }

    /**
     * One meter's share of a tenant's electricity, shown as its own bill line.
     * {@code units} is null when the meter is shared (the share is not a unit count).
     * The parts of a tenant always add up to their electricity amount.
     */
    public record ElecPart(String label, BigDecimal units, BigDecimal rate, BigDecimal amount, String note) {}

    /**
     * @param roomToMembership roomId → billable membershipId (vacant/absent rooms omitted)
     */
    public SubMeteredResult computeSubMetered(Property property, CreateBillingRunRequest req,
                                              Map<UUID, UUID> roomToMembership, RoundingMethod method,
                                              List<MemberInfo> members, int daysInPeriod) {
        return computeSubMetered(property, req, roomToMembership, method, members, daysInPeriod,
                req.getPeriodStartBs(), req.getPeriodEndBs());
    }

    /**
     * Batch 30: units come from the confirmed readings dated in {@code (fromBs, toBs]},
     * the run's reading window (see BillingRunService#electricityWindow), not the
     * calendar month: a reading taken on the bill date counts for the month just ended.
     */
    public SubMeteredResult computeSubMetered(Property property, CreateBillingRunRequest req,
                                              Map<UUID, UUID> roomToMembership, RoundingMethod method,
                                              List<MemberInfo> members, int daysInPeriod,
                                              String fromBs, String toBs) {
        Map<UUID, MemberInfo> memberById = new HashMap<>();
        for (MemberInfo mi : members) memberById.put(mi.membershipId(), mi);
        // Rooms are mapped as of the period end, as before.
        String asOfBs = req.getPeriodEndBs();

        List<Meter> elec = meterRepository.findByPropertyIdAndMeterPurposeAndActiveTrue(
                property.getId(), Meter.MeterPurpose.ELECTRICITY);
        List<Meter> subs = elec.stream().filter(m -> m.getMeterType() == MeterType.TENANT_SUPPLY).toList();
        Meter main = elec.stream().filter(m -> m.getMeterType() == MeterType.MAIN).findFirst().orElse(null);

        if (subs.isEmpty()) {
            throw new InvalidOperationException(
                    "SUB_METERED electricity requires at least one active TENANT_SUPPLY meter");
        }

        // Rate + (for blended) the NEA snapshot.
        BigDecimal rate;
        NeaSnapshot nea = null;
        BigDecimal mainUnits = main != null ? unitsInWindow(main.getId(), fromBs, toBs) : null;

        if (property.getNeaTariffMode() == NeaTariffMode.BLENDED_RATE) {
            if (main == null) {
                throw new InvalidOperationException(
                        "BLENDED_RATE requires an active MAIN electricity meter to measure total units");
            }
            if (mainUnits.compareTo(BigDecimal.ZERO) <= 0) {
                throw new InvalidOperationException(
                        "BLENDED_RATE: no confirmed main-meter consumption in " + fromBs + ".." + toBs
                                + " — cannot derive a blended rate (enter/confirm the main reading first)");
            }
            nea = blended(toBs, mainUnits);
            rate = nea.blendedRate();
        } else {
            rate = require(req.getElectricityRatePerUnit(),
                    "electricityRatePerUnit is required for SUB_METERED FLAT_RATE electricity");
        }

        // Per sub-meter: units → amount → attribute to covered membership(s).
        Map<UUID, BigDecimal> amountByMembership = new HashMap<>();
        Map<UUID, String> noteByMembership = new HashMap<>();
        Map<UUID, List<ElecPart>> parts = new HashMap<>();
        BigDecimal subUnitsTotal = BigDecimal.ZERO;

        for (Meter sub : subs) {
            List<MeterReading> inWindow = readingRepository.findConsumptionInWindow(sub.getId(), fromBs, toBs);
            BigDecimal units = inWindow.stream().map(MeterReading::getConsumption)
                    .reduce(BigDecimal.ZERO, BigDecimal::add);
            subUnitsTotal = subUnitsTotal.add(units);
            boolean hasReading = !inWindow.isEmpty();
            // Batch 36: a skipped month bills nothing here; the next reading covers both.
            boolean skipped = !hasReading && skips.existsByMeterIdAndPeriodCloseBs(sub.getId(), toBs);

            // Batch 39 (CR-61): every reading cuts the meter into stretches; each
            // stretch is split among the tenancies on the meter's rooms in it, by
            // days present. Tenancies not billed in this run (a leaver already
            // settled) take their share away from the others: it is billed to nobody here.
            MeterShares ms = meterShares(sub, inWindow, memberById.keySet());
            java.util.Set<UUID> onMeter = new java.util.LinkedHashSet<>(ms.units().keySet());
            if (!hasReading && !skipped) {
                // Tenants on the meter now still get the "reading pending" note.
                for (MeterRoomCoverage cov : coverageRepository.findActiveAsOf(sub.getId(), asOfBs)) {
                    UUID mid = roomToMembership.get(cov.getRoomId());
                    if (mid != null) onMeter.add(mid);
                }
            }
            if (onMeter.isEmpty()) {
                // Vacant/landlord meter - counted in the overage total, billed to nobody (M14).
                continue;
            }
            String pending = hasReading ? ms.note() : skipped ? "reading skipped this month" : "reading pending";
            int sharing = ms.tenants();
            for (UUID mid : onMeter) {
                BigDecimal own = ms.units().getOrDefault(mid, BigDecimal.ZERO).setScale(2, RoundingMode.HALF_UP);
                BigDecimal amount = round(own.multiply(rate), method);
                addAmount(amountByMembership, mid, amount);
                String shared = sharing > 1 ? "shared: " + ms.meterUnits().stripTrailingZeros().toPlainString()
                        + " units, " + sharing + " tenants" : null;
                addPart(parts, mid, new ElecPart(sub.getLabel(), own, rate, amount, joinNotes(shared, pending)));
                if (!hasReading && !skipped) {
                    // A room can be on several sub-meters: name the meter, and keep
                    // the notes of the tenant's other meters.
                    addNote(noteByMembership, mid, "electricity reading pending for " + sub.getLabel() + " (B3)");
                } else if (ms.byDays().contains(mid)) {
                    addNote(noteByMembership, mid, "split by days on " + sub.getLabel() + " (no reading on the change day)");
                }
            }
        }

        // M2: infrastructure meters (pump, stairs, common lights). Their units are
        // shared by the tenancies they serve - every tenancy (GLOBAL) or those
        // with a room on a scoped floor (SCOPED) - by days present and weight
        // (the meter's split rule, else the property's). With nobody in scope the
        // owner absorbs them. They count with the sub-meters in the M17 check, so
        // "common units" below are what no meter explains.
        for (Meter infra : elec.stream().filter(m -> m.getMeterType() == MeterType.INFRASTRUCTURE).toList()) {
            BigDecimal units = unitsInWindow(infra.getId(), fromBs, toBs);
            subUnitsTotal = subUnitsTotal.add(units);
            if (units.signum() <= 0) {
                continue;
            }
            List<MemberInfo> scope = infraScope(infra, members);
            if (scope.isEmpty()) {
                continue;
            }
            BigDecimal cost = round(units.multiply(rate), method);
            List<SegmentEngine.MemberWindow> windows = new ArrayList<>(scope.size());
            for (MemberInfo mi : scope) {
                windows.add(new SegmentEngine.MemberWindow(mi.membershipId(), mi.startDay(), mi.endDay(),
                        infraWeight(infra, mi)));
            }
            BillingMath.SplitResult sr = SegmentEngine.splitShared(cost, daysInPeriod, windows, method,
                    property.getRoundingRemainderTo());
            for (int i = 0; i < scope.size(); i++) {
                UUID mid = scope.get(i).membershipId();
                addAmount(amountByMembership, mid, sr.shares().get(i));
                noteByMembership.merge(mid, "incl. shared meter " + infra.getLabel(), (a, b) -> a + "; " + b);
                addPart(parts, mid, new ElecPart(infra.getLabel(), null, rate, sr.shares().get(i),
                        "shared: " + units.stripTrailingZeros().toPlainString() + " units"));
            }
        }

        // Common units (M17) + optional allocation to tenants at the blended rate.
        OverageOutcome overage = null;
        if (main != null) {
            BigDecimal commonUnits = mainUnits.subtract(subUnitsTotal).max(BigDecimal.ZERO);
            BigDecimal thresholdPct = property.getOverageThresholdPercent();
            BigDecimal allowed = mainUnits.multiply(BigDecimal.ONE.add(thresholdPct.movePointLeft(2)));
            boolean over = subUnitsTotal.compareTo(allowed) > 0;
            overage = new OverageOutcome(mainUnits, subUnitsTotal, commonUnits, thresholdPct, over);

            if (over) {
                log.warn("M17 overage — property: {}, subUnits: {} > allowed: {} (main {} + {}%)",
                        property.getId(), subUnitsTotal, allowed, mainUnits, thresholdPct);
                if (property.getOverageAction() == OverageAction.BLOCK) {
                    throw new InvalidOperationException(
                            "M17 overage: sub-meter units " + subUnitsTotal + " exceed main-meter "
                                    + mainUnits + " + " + thresholdPct + "% threshold; overage action = BLOCK");
                }
            }

            // Blended mode with common-units-charged: allocate the common units to tenants at
            // the blended rate so Σ(billed electricity) reconciles to the full NEA bill (B9).
            if (nea != null && property.isCommonUnitsChargedToTenants()
                    && commonUnits.compareTo(BigDecimal.ZERO) > 0 && !amountByMembership.isEmpty()) {
                BigDecimal commonCost = round(commonUnits.multiply(rate), method);
                List<UUID> owing = new ArrayList<>(amountByMembership.keySet());
                List<BigDecimal> ones = owing.stream().map(m -> BigDecimal.ONE).toList();
                BillingMath.SplitResult sr = BillingMath.split(commonCost, ones, method,
                        property.getRoundingRemainderTo());
                for (int i = 0; i < owing.size(); i++) {
                    addAmount(amountByMembership, owing.get(i), sr.shares().get(i));
                    noteByMembership.merge(owing.get(i), "incl. common-area units",
                            (a, b) -> a + "; " + b);
                    addPart(parts, owing.get(i), new ElecPart("Common area", null, rate, sr.shares().get(i),
                            "shared: " + commonUnits.stripTrailingZeros().toPlainString() + " units"));
                }
            }
        }

        return new SubMeteredResult(amountByMembership, noteByMembership, nea, overage, parts);
    }

    /** Batch 39: one meter's units per billed tenancy over the run window. */
    record MeterShares(Map<UUID, BigDecimal> units, BigDecimal meterUnits, int tenants, java.util.Set<UUID> byDays,
                       String note) {
    }

    /**
     * Splits every stretch of [sub] in the window (one per confirmed reading:
     * from the reading before it to it) among the tenancies on its rooms by
     * days present (CR-61). A stretch can start before the window when the
     * previous month was skipped. Only [billed] tenancies get units here; a
     * leaver's share was billed on their settlement bill. A leaver who closed
     * on an estimate caps the others at the stretch units minus it; a leaver
     * who proceeded without a reading leaves their day share to nobody (MR-010).
     */
    MeterShares meterShares(Meter sub, List<MeterReading> inWindow, java.util.Set<UUID> billed) {
        Map<UUID, BigDecimal> out = new java.util.LinkedHashMap<>();
        java.util.Set<UUID> present = new java.util.HashSet<>();
        java.util.Set<UUID> byDays = new java.util.HashSet<>();
        BigDecimal meterUnits = BigDecimal.ZERO;
        BigDecimal leaverUnits = BigDecimal.ZERO;
        String prev = null;
        for (MeterReading r : inWindow) {
            String to = r.getReadingDateBs();
            String from = prev;
            if (from == null) {
                List<MeterReading> before = readingRepository.findLatestConfirmedOnOrBefore(sub.getId(),
                        com.renterp.common.util.BsCalendar.addDays(to, -1), PageRequest.of(0, 1));
                from = before.isEmpty() ? to : before.get(0).getReadingDateBs();
            }
            prev = to;
            BigDecimal units = r.getConsumption();
            meterUnits = meterUnits.add(units);
            StretchAllocator.Split sp = StretchAllocator.split(units, from, to, presences(sub.getId(), from, to));
            Map<UUID, BigDecimal> shares = sp.units();
            if (moveOutMeters != null) {
                for (com.renterp.domain.moveout.entity.MoveOutMeter row : moveOutMeters.findClosedInWindow(sub.getId(),
                        from, to)) {
                    UUID leaver = leaverOf(row);
                    if (row.getMode() == com.renterp.domain.moveout.entity.MoveOutMeter.Mode.ESTIMATE && leaver != null) {
                        shares = StretchAllocator.capForEstimate(shares, leaver, units, row.getUnits());
                    }
                }
            }
            boolean split = sp.byDays();
            for (Map.Entry<UUID, BigDecimal> e : shares.entrySet()) {
                present.add(e.getKey());
                if (billed.contains(e.getKey())) {
                    out.merge(e.getKey(), e.getValue(), BigDecimal::add);
                    if (split) byDays.add(e.getKey());
                } else {
                    leaverUnits = leaverUnits.add(e.getValue());
                }
            }
        }
        String note = leaverUnits.signum() > 0
                ? "after the leaver's part (" + leaverUnits.setScale(2, RoundingMode.HALF_UP).stripTrailingZeros()
                        .toPlainString() + " units)" : null;
        return new MeterShares(out, meterUnits, present.size(), byDays, note);
    }

    /** Batch 39: who lived in the meter's rooms in {@code (from, to]} (room assignments, CR-61). */
    private List<StretchAllocator.Presence> presences(UUID meterId, String from, String to) {
        if (assignments == null) {
            return List.of();
        }
        List<UUID> rooms = coverageRepository.findActiveAsOf(meterId, to).stream()
                .map(MeterRoomCoverage::getRoomId).toList();
        if (rooms.isEmpty()) {
            return List.of();
        }
        List<StretchAllocator.Presence> out = new ArrayList<>();
        for (com.renterp.domain.tenancy.entity.RoomAssignment a : assignments.findOverlapping(rooms, from, to)) {
            String start = a.getEffectiveFromBs();
            // CR-58 / MTR-079: a newcomer whose skipped-meter task expired is billed
            // from the old reading, as if there the whole stretch.
            if (expiredMoveInTask(meterId, a.getMembershipId(), start)) {
                start = from;
            }
            out.add(new StretchAllocator.Presence(a.getMembershipId(), start, a.getEffectiveToBs()));
        }
        return out;
    }

    private boolean expiredMoveInTask(UUID meterId, UUID membershipId, String moveInBs) {
        return readingTasks != null && readingTasks.existsByMeterIdAndMembershipIdAndKindAndStatusAndMoveInBs(meterId,
                membershipId, com.renterp.domain.meterreading.entity.ReadingTask.Kind.MOVE_IN_SKIPPED,
                com.renterp.domain.meterreading.entity.ReadingTask.Status.EXPIRED, moveInBs);
    }

    private UUID leaverOf(com.renterp.domain.moveout.entity.MoveOutMeter row) {
        return moveOuts == null ? null : moveOuts.findById(row.getMoveOutId())
                .map(com.renterp.domain.moveout.entity.MoveOut::getMembershipId).orElse(null);
    }

    private static void addPart(Map<UUID, List<ElecPart>> parts, UUID membershipId, ElecPart part) {
        parts.computeIfAbsent(membershipId, k -> new ArrayList<>()).add(part);
    }

    private static String joinNotes(String a, String b) {
        if (a == null || a.isBlank()) return b;
        if (b == null || b.isBlank()) return a;
        return a + "; " + b;
    }

    // ── M2: infrastructure meters ──────────────────────────────────────────────

    private List<MemberInfo> infraScope(Meter infra, List<MemberInfo> members) {
        if (infra.getInfrastructureScopeType() != Meter.InfrastructureScopeType.SCOPED) {
            return members;
        }
        java.util.Set<UUID> floors = new java.util.HashSet<>();
        scopeRepository.findByMeterIdOrderByCreatedAtAsc(infra.getId()).forEach(s -> {
            if (s.getFloorId() != null) floors.add(s.getFloorId());
        });
        return members.stream().filter(mi -> mi.floorIds().stream().anyMatch(floors::contains)).toList();
    }

    private static BigDecimal infraWeight(Meter infra, MemberInfo mi) {
        if (infra.getSplitRuleOverride() == null) {
            return mi.weight();
        }
        return switch (infra.getSplitRuleOverride()) {
            case EQUAL -> BigDecimal.ONE;
            case ROOM_WEIGHTED -> BigDecimal.valueOf(Math.max(1, mi.rooms()));
            case CUSTOM -> mi.weight();
        };
    }

    // ── M2: MAIN_METER_ONLY from the main meter ────────────────────────────────

    /**
     * The property's electricity cost for the period from its MAIN meter's
     * confirmed readings: the NEA bill for those units (BLENDED_RATE) or units x
     * {@code electricityRatePerUnit} (FLAT_RATE). Used when the owner does not
     * type the total.
     */
    public MainMeterTotal mainMeterTotal(Property property, CreateBillingRunRequest req, RoundingMethod method) {
        return mainMeterTotal(property, req, method, req.getPeriodStartBs(), req.getPeriodEndBs());
    }

    /** Batch 30: as above, with the run's reading window {@code (fromBs, toBs]}. */
    public MainMeterTotal mainMeterTotal(Property property, CreateBillingRunRequest req, RoundingMethod method,
                                         String fromBs, String toBs) {
        Meter main = meterRepository.findByPropertyIdAndMeterPurposeAndActiveTrue(
                        property.getId(), Meter.MeterPurpose.ELECTRICITY).stream()
                .filter(m -> m.getMeterType() == MeterType.MAIN).findFirst()
                .orElseThrow(() -> new InvalidOperationException("ELECTRICITY_TOTAL_REQUIRED",
                        "electricityTotalAmount is required for MAIN_METER_ONLY electricity "
                                + "(or add a main meter and record its readings)"));
        BigDecimal units = unitsInWindow(main.getId(), fromBs, toBs);
        if (units.signum() <= 0) {
            throw new InvalidOperationException("ELECTRICITY_TOTAL_REQUIRED",
                    "No confirmed main-meter reading in this period - enter the electricity total, "
                            + "or record and confirm the main meter reading first");
        }
        if (property.getNeaTariffMode() == NeaTariffMode.BLENDED_RATE) {
            NeaSnapshot nea = blended(req.getPeriodEndBs(), units);
            return new MainMeterTotal(units, nea.totalBill(), nea);
        }
        BigDecimal rate = require(req.getElectricityRatePerUnit(),
                "electricityRatePerUnit (or electricityTotalAmount) is required for MAIN_METER_ONLY electricity");
        return new MainMeterTotal(units, round(units.multiply(rate), method), null);
    }

    // ── NEA blended rate ───────────────────────────────────────────────────────

    private NeaSnapshot blended(String asOfBs, BigDecimal totalUnits) {
        List<TariffVersion> hits = tariffRepository.findEffectiveOn(asOfBs, PageRequest.of(0, 1));
        if (hits.isEmpty()) {
            throw new ResourceNotFoundException("TariffVersion", "effectiveOn", asOfBs);
        }
        TariffVersion t = hits.get(0);

        BigDecimal energyCost = applySlabs(t.getSlabs(), totalUnits);
        BigDecimal preVat = energyCost.add(t.getDemandCharge()).add(t.getServiceCharge());
        if (preVat.compareTo(t.getMinimumCharge()) < 0) {
            preVat = t.getMinimumCharge();
        }
        BigDecimal vat = preVat.multiply(t.getVatPercent()).movePointLeft(2).setScale(2, RoundingMode.HALF_UP);
        BigDecimal totalBill = preVat.add(vat).setScale(2, RoundingMode.HALF_UP);
        BigDecimal blendedRate = totalBill.divide(totalUnits, RATE_SCALE, RoundingMode.HALF_UP);

        return new NeaSnapshot(t.getId(), totalUnits.setScale(2, RoundingMode.HALF_UP),
                energyCost.setScale(2, RoundingMode.HALF_UP), t.getDemandCharge(),
                vat, totalBill, blendedRate);
    }

    /**
     * Apply an ordered NEA slab table to a unit total. Each slab's {@code uptoUnits} is the
     * cumulative inclusive upper bound; the final slab has {@code uptoUnits == null} (open-ended).
     * Units falling in each band are charged at that band's {@code ratePerUnit}.
     */
    static BigDecimal applySlabs(List<TariffVersion.Slab> slabs, BigDecimal units) {
        if (slabs == null || slabs.isEmpty()) {
            throw new InvalidOperationException(
                    "BLENDED_RATE: the effective tariff version has no slabs configured");
        }
        BigDecimal cost = BigDecimal.ZERO;
        BigDecimal lower = BigDecimal.ZERO;      // cumulative units already priced
        BigDecimal remaining = units;
        for (TariffVersion.Slab slab : slabs) {
            if (remaining.compareTo(BigDecimal.ZERO) <= 0) break;
            BigDecimal band;
            if (slab.getUptoUnits() == null) {
                band = remaining;                // open-ended final slab
            } else {
                BigDecimal upto = BigDecimal.valueOf(slab.getUptoUnits());
                band = upto.subtract(lower).min(remaining).max(BigDecimal.ZERO);
                lower = upto;
            }
            cost = cost.add(band.multiply(slab.getRatePerUnit()));
            remaining = remaining.subtract(band);
        }
        // Units beyond the last bounded slab with no open-ended slab: charge at the last rate.
        if (remaining.compareTo(BigDecimal.ZERO) > 0) {
            cost = cost.add(remaining.multiply(slabs.get(slabs.size() - 1).getRatePerUnit()));
        }
        return cost;
    }

    // ── helpers ────────────────────────────────────────────────────────────────

    private BigDecimal unitsInWindow(UUID meterId, String fromBs, String toBs) {
        return readingRepository.findConsumptionInWindow(meterId, fromBs, toBs).stream()
                .map(MeterReading::getConsumption)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    /** Adds [note] to the tenant's notes ("; "-joined), skipping a repeat. */
    private static void addNote(Map<UUID, String> notes, UUID membershipId, String note) {
        if (note == null || note.isBlank()) {
            return;
        }
        notes.merge(membershipId, note, (a, b) -> a.contains(b) ? a : a + "; " + b);
    }

    private static void addAmount(Map<UUID, BigDecimal> map, UUID key, BigDecimal amt) {
        map.merge(key, amt, BigDecimal::add);
    }

    private static BigDecimal round(BigDecimal value, RoundingMethod method) {
        return BillingMath.round(value, method);
    }

    private static BigDecimal require(BigDecimal value, String message) {
        if (value == null) throw new InvalidOperationException(message);
        return value;
    }
}
