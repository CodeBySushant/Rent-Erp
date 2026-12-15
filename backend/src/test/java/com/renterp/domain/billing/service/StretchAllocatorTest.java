package com.renterp.domain.billing.service;

import com.renterp.domain.billing.service.StretchAllocator.Presence;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Batch 39: the allocation engine of the flow map (CR-61), checked against its
 * worked cases. Stretch (2083-03-32, 2083-04-31] is a 31-day month.
 */
class StretchAllocatorTest {

    private static final String FROM = "2083-03-32";
    private static final String TO = "2083-04-31";
    private final UUID a = UUID.randomUUID();
    private final UUID b = UUID.randomUUID();
    private final UUID c = UUID.randomUUID();

    private static BigDecimal d(String v) {
        return new BigDecimal(v);
    }

    @Test
    void sameTenantsTheWholeStretchSplitEqually() {
        StretchAllocator.Split s = StretchAllocator.split(d("326"), FROM, TO,
                List.of(new Presence(a, "2083-01-01", null), new Presence(b, "2083-01-01", null)));
        assertThat(s.units().get(a)).isEqualByComparingTo("163");
        assertThat(s.units().get(b)).isEqualByComparingTo("163");
        assertThat(s.byDays()).isFalse();
    }

    @Test
    void aNewcomerWithNoReadingSplitsByDays() {
        // M1: D joins on day 15 of 31 (17 days there); 368 units.
        StretchAllocator.Split s = StretchAllocator.split(d("368"), FROM, TO, List.of(
                new Presence(a, "2083-01-01", null), new Presence(b, "2083-01-01", null),
                new Presence(c, "2083-04-14", null)));
        assertThat(s.units().get(a)).isEqualByComparingTo("150.3656");
        assertThat(s.units().get(c)).isEqualByComparingTo("67.2688");
        assertThat(s.byDays()).isTrue();
    }

    @Test
    void aRoomChangeWithNoReadingSplitsByDays() {
        // R4: C arrives by room change on day 15; the GF meter could not be read.
        Map<UUID, BigDecimal> u = StretchAllocator.split(d("294"), FROM, TO, List.of(
                new Presence(a, "2083-01-01", null), new Presence(c, "2083-04-14", null))).units();
        assertThat(u.get(a)).isEqualByComparingTo("213.3871");
        assertThat(u.get(c)).isEqualByComparingTo("80.6129");
    }

    @Test
    void aReadingOnTheMoveDayCutsTheNewcomerOut() {
        // The move-day reading ends the stretch before the newcomer's first day.
        assertThat(StretchAllocator.split(d("50"), FROM, "2083-04-15",
                List.of(new Presence(c, "2083-04-15", null))).units()).isEmpty();
        // The leaver of that day is on the meter up to the reading.
        assertThat(StretchAllocator.split(d("50"), FROM, "2083-04-15",
                List.of(new Presence(a, "2083-01-01", "2083-04-15"))).units().get(a)).isEqualByComparingTo("50");
    }

    @Test
    void anEmptyStretchIsBilledToNobodyAndEmptyDaysGetNoUnits() {
        assertThat(StretchAllocator.split(d("9"), FROM, TO, List.of()).units()).isEmpty();
        // Alone after an empty spell: all the stretch's units.
        assertThat(StretchAllocator.split(d("60"), FROM, TO, List.of(new Presence(a, "2083-04-20", null)))
                .units().get(a)).isEqualByComparingTo("60");
    }

    @Test
    void aTenantWithTwoRoomsOnTheMeterCountsOnce() {
        Map<UUID, BigDecimal> u = StretchAllocator.split(d("100"), FROM, TO, List.of(
                new Presence(a, "2083-01-01", null), new Presence(a, "2083-02-01", null),
                new Presence(b, "2083-01-01", null))).units();
        assertThat(u.get(a)).isEqualByComparingTo("50");
        assertThat(u.get(b)).isEqualByComparingTo("50");
    }

    @Test
    void anEstimateIsFinalAndCapsTheOthers() {
        // R3: A left on day 10 with an estimate of 54; B pays at most 125 - 54.
        Map<UUID, BigDecimal> raw = StretchAllocator.split(d("125"), FROM, "2083-04-14", List.of(
                new Presence(a, "2083-01-01", "2083-04-10"), new Presence(b, "2083-01-01", null))).units();
        Map<UUID, BigDecimal> capped = StretchAllocator.capForEstimate(raw, a, d("125"), d("54"));
        assertThat(capped).doesNotContainKey(a);
        assertThat(capped.get(b)).isEqualByComparingTo("71");
    }

    @Test
    void aLowEstimateLeavesTheOthersTheirDayShare() {
        Map<UUID, BigDecimal> raw = StretchAllocator.split(d("125"), FROM, "2083-04-14", List.of(
                new Presence(a, "2083-01-01", "2083-04-10"), new Presence(b, "2083-01-01", null))).units();
        assertThat(StretchAllocator.capForEstimate(raw, a, d("125"), d("5")).get(b)).isEqualByComparingTo(raw.get(b));
    }
}
