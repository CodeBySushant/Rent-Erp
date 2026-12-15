package com.renterp.domain.billing.service;

import com.renterp.common.util.BsCalendar;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Batch 39: splits one stretch of a sub-meter (the units between two
 * confirmed readings) among the tenancies on its rooms (the flow map's
 * allocation engine, CR-61).
 *
 * <ul>
 *   <li>Every reading cuts the meter, so a stretch never crosses a reading
 *       and no unit is billed twice.</li>
 *   <li>The stretch's units are spread evenly over the days someone was on
 *       the meter, and each day's units are shared equally by the tenancies
 *       there that day. Tenancies there the whole stretch therefore split
 *       equally; when tenants changed with no reading that day it is a split
 *       by days (CR-61, the flow map's cases M1 and R4).</li>
 *   <li>Empty days get no units: the units go to the days someone was there.
 *       With nobody there the stretch is billed to nobody.</li>
 *   <li>A tenancy counts once a day, however many of its rooms the meter
 *       covers.</li>
 * </ul>
 *
 * <p>Days use the readings' half-open convention: a presence
 * {@code (fromBs, toBs]} counts the days after {@code fromBs} up to and
 * including {@code toBs}. A room assignment from its start date to its end
 * date therefore does not count its first day, so a reading taken on the move
 * day belongs to the stretch before the newcomer, and a tenant who leaves on a
 * date (or changes room on it) is on the old meter up to that day's reading.
 */
public final class StretchAllocator {

    private StretchAllocator() {
    }

    /** A tenancy on the meter's rooms for {@code (fromBs, toBs]}; {@code toBs} null = still there. */
    public record Presence(UUID membershipId, String fromBs, String toBs) {
    }

    /** The split of one stretch: units per tenancy (scale 4) and whether it was by days. */
    public record Split(Map<UUID, BigDecimal> units, boolean byDays) {
    }

    /** Splits [units] of the stretch {@code (stretchFrom, stretchTo]} among [presences]. */
    public static Split split(BigDecimal units, String stretchFrom, String stretchTo, List<Presence> presences) {
        Map<UUID, BigDecimal> out = new LinkedHashMap<>();
        if (units == null || stretchFrom == null || stretchTo == null || stretchFrom.compareTo(stretchTo) >= 0) {
            return new Split(out, false);
        }
        List<List<UUID>> daily = new ArrayList<>();
        String day = stretchFrom;
        while (day.compareTo(stretchTo) < 0) {
            day = BsCalendar.addDays(day, 1);
            java.util.LinkedHashSet<UUID> here = new java.util.LinkedHashSet<>();
            for (Presence p : presences) {
                boolean after = p.fromBs() == null || p.fromBs().compareTo(day) < 0;
                boolean before = p.toBs() == null || p.toBs().compareTo(day) >= 0;
                if (after && before) {
                    here.add(p.membershipId());
                }
            }
            daily.add(new ArrayList<>(here));
        }
        long occupied = daily.stream().filter(d -> !d.isEmpty()).count();
        if (occupied == 0) {
            return new Split(out, false);
        }
        BigDecimal perDay = units.divide(BigDecimal.valueOf(occupied), 10, RoundingMode.HALF_UP);
        java.util.Set<java.util.Set<UUID>> sets = new java.util.HashSet<>();
        for (List<UUID> d : daily) {
            if (d.isEmpty()) {
                continue;
            }
            sets.add(new java.util.HashSet<>(d));
            BigDecimal each = perDay.divide(BigDecimal.valueOf(d.size()), 10, RoundingMode.HALF_UP);
            for (UUID mid : d) {
                out.merge(mid, each, BigDecimal::add);
            }
        }
        out.replaceAll((k, v) -> v.setScale(4, RoundingMode.HALF_UP));
        return new Split(out, sets.size() > 1);
    }

    /**
     * CR-61: a leaver who closed on an estimate inside this stretch. The
     * estimate is final, and everyone else together pays at most the stretch
     * units minus it (never more than their day shares). Shares are scaled
     * down proportionally when the cap bites; the leaver's own share is
     * dropped (it was billed on their settlement bill).
     */
    public static Map<UUID, BigDecimal> capForEstimate(Map<UUID, BigDecimal> shares, UUID leaver,
                                                       BigDecimal units, BigDecimal estimate) {
        Map<UUID, BigDecimal> others = new LinkedHashMap<>(shares);
        others.remove(leaver);
        BigDecimal sum = others.values().stream().reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal cap = units.subtract(estimate == null ? BigDecimal.ZERO : estimate).max(BigDecimal.ZERO);
        if (sum.compareTo(cap) <= 0 || sum.signum() == 0) {
            return others;
        }
        Map<UUID, BigDecimal> out = new LinkedHashMap<>();
        for (Map.Entry<UUID, BigDecimal> e : others.entrySet()) {
            out.put(e.getKey(), e.getValue().multiply(cap).divide(sum, 4, RoundingMode.HALF_UP));
        }
        return out;
    }
}
