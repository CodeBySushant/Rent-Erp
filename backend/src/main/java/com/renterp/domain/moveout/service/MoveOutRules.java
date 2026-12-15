package com.renterp.domain.moveout.service;

import com.renterp.common.util.BsCalendar;
import com.renterp.domain.moveout.entity.MoveOut.Path;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;

/**
 * Batch 38: the date rules of a move-out (flow map, "Move-out: every way it
 * starts"). Pure functions, so they are tested on their own.
 *
 * <p>A billing cycle is a BS month (Rentlo bills each month's rent on its own
 * bill), so a cycle end is the last day of a BS month.
 */
public final class MoveOutRules {

    /** CR-22: a tenant picks one of the next 4 cycle ends, or any later date. */
    public static final int LISTED_CYCLE_ENDS = 4;

    private MoveOutRules() {
    }

    /** The current cycle end (end of today's BS month) and the next three. */
    public static List<String> listedCycleEnds(String todayBs) {
        List<String> out = new ArrayList<>(LISTED_CYCLE_ENDS);
        String end = BsCalendar.monthEnd(todayBs);
        for (int i = 0; i < LISTED_CYCLE_ENDS; i++) {
            out.add(end);
            end = BsCalendar.monthEnd(BsCalendar.addDays(end, 1));
        }
        return out;
    }

    /**
     * CR-22/27, CR-47: where the vacate date falls, decided on the day the
     * move-out is approved (a Force Vacate on the day it is given).
     * <ul>
     *   <li>A: before the current cycle end (a past date too);</li>
     *   <li>C: one of the listed cycle ends;</li>
     *   <li>B: any other later date.</li>
     * </ul>
     */
    public static Path classify(String vacateBs, String todayBs) {
        String currentEnd = BsCalendar.monthEnd(todayBs);
        if (vacateBs.compareTo(currentEnd) < 0) {
            return Path.A;
        }
        return listedCycleEnds(todayBs).contains(vacateBs) ? Path.C : Path.B;
    }

    /** Days the notice falls short of the property's notice period (0 when enough). */
    public static int noticeShortfall(String noticeBs, String vacateBs, int noticeDays) {
        long given = BsCalendar.daysBetween(noticeBs, vacateBs);
        return (int) Math.max(0, noticeDays - Math.max(0, given));
    }

    // ── Rent (CR-13) ─────────────────────────────────────────────────────────

    /** The days a monthly bill charged rent for: {@code [fromBs, toBs]}, and the rent it charged. */
    public record BilledRent(String monthBs, String fromBs, String toBs, BigDecimal rent) {
        int days() {
            return (int) BsCalendar.inclusiveDays(fromBs, toBs);
        }
    }

    /** One settlement rent line: a month's charge for unbilled days, or a credit for prepaid days. */
    public record RentLine(String monthBs, int days, int daysInMonth, BigDecimal amount, boolean credit) {}

    /**
     * Rent on the settlement bill (CR-13). Days after the vacate date that a
     * monthly bill already charged are credited (unused prepaid rent); days up
     * to the vacate date after the last billed day are charged, each month at
     * {@code monthlyRent} prorated by its days. Rentlo bills each BS month's
     * rent on that month's bill; nothing is billed twice and history is kept.
     *
     * @param billed      the tenancy's live monthly bills with rent
     * @param startedBs   the tenancy's first day (charging starts here when nothing was billed)
     * @param vacateBs    the vacate date (the tenant's last day)
     * @param monthlyRent the rent of the tenant's rooms on the vacate date
     */
    public static List<RentLine> rent(List<BilledRent> billed, String startedBs, String vacateBs,
                                      BigDecimal monthlyRent) {
        List<RentLine> out = new ArrayList<>();
        String lastBilled = null;
        for (BilledRent b : billed) {
            if (lastBilled == null || b.toBs().compareTo(lastBilled) > 0) {
                lastBilled = b.toBs();
            }
            // Prepaid days after the vacate date.
            String creditFrom = later(b.fromBs(), BsCalendar.addDays(vacateBs, 1));
            if (creditFrom.compareTo(b.toBs()) <= 0 && b.rent().signum() > 0 && b.days() > 0) {
                int days = (int) BsCalendar.inclusiveDays(creditFrom, b.toBs());
                BigDecimal amount = b.rent().multiply(BigDecimal.valueOf(days))
                        .divide(BigDecimal.valueOf(b.days()), 2, RoundingMode.HALF_UP);
                out.add(new RentLine(b.monthBs(), days, b.days(), amount, true));
            }
        }
        // Unbilled days up to the vacate date, month by month.
        String from = lastBilled == null ? startedBs : BsCalendar.addDays(lastBilled, 1);
        if (monthlyRent != null && monthlyRent.signum() > 0) {
            while (from.compareTo(vacateBs) <= 0) {
                String monthEnd = BsCalendar.monthEnd(from);
                String to = monthEnd.compareTo(vacateBs) < 0 ? monthEnd : vacateBs;
                int days = (int) BsCalendar.inclusiveDays(from, to);
                int inMonth = (int) BsCalendar.inclusiveDays(BsCalendar.monthStart(from), monthEnd);
                BigDecimal amount = monthlyRent.multiply(BigDecimal.valueOf(days))
                        .divide(BigDecimal.valueOf(inMonth), 2, RoundingMode.HALF_UP);
                out.add(new RentLine(from.substring(0, 7), days, inMonth, amount, false));
                from = BsCalendar.addDays(to, 1);
            }
        }
        return out;
    }

    // ── Deposit refund reminders (CR-28) ─────────────────────────────────────

    /** Days after the refund was started when reminder {@code n} (1-based) is due: 1, 3, 7, then weekly. */
    public static int reminderDay(int n) {
        return switch (n) {
            case 1 -> 1;
            case 2 -> 3;
            case 3 -> 7;
            default -> 7 * (n - 2);
        };
    }

    /** True when the next reminder is due {@code daysWaiting} days after the refund was started. */
    public static boolean reminderDue(int remindersSent, long daysWaiting) {
        return daysWaiting >= reminderDay(remindersSent + 1);
    }

    private static String later(String a, String b) {
        return a.compareTo(b) >= 0 ? a : b;
    }
}
