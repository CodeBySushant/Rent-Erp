package com.renterp.domain.meterreading.service;

import com.renterp.domain.meter.entity.Meter;
import com.renterp.domain.meter.repository.MeterRepository;
import com.renterp.domain.meterreading.entity.MeterReading;
import com.renterp.domain.meterreading.entity.MeterReading.ReadingStatus;
import com.renterp.domain.meterreading.entity.ReadingTask;
import com.renterp.domain.meterreading.entity.ReadingTask.Status;
import com.renterp.domain.meterreading.repository.MeterReadingRepository;
import com.renterp.domain.meterreading.repository.MeterReadingSkipRepository;
import com.renterp.domain.meterreading.repository.ReadingTaskRepository;
import com.renterp.domain.property.entity.Property;
import com.renterp.domain.property.repository.PropertyRepository;
import jakarta.persistence.EntityManager;
import jakarta.persistence.TypedQuery;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/** Batch 40: the monthly reading as a task (CR-53, CR-35). */
class MonthlyTaskServiceTest {

    private final ReadingTaskRepository tasks = mock(ReadingTaskRepository.class);
    private final MeterRepository meters = mock(MeterRepository.class);
    private final MeterReadingRepository readings = mock(MeterReadingRepository.class);
    private final MeterReadingSkipRepository skips = mock(MeterReadingSkipRepository.class);
    private final PropertyRepository properties = mock(PropertyRepository.class);
    private final EntityManager em = mock(EntityManager.class);
    @SuppressWarnings("unchecked")
    private final TypedQuery<MeterReading> query = mock(TypedQuery.class, RETURNS_SELF);
    private final MonthlyTaskService service =
            new MonthlyTaskService(tasks, meters, readings, skips, properties, em);

    private final UUID propertyId = UUID.randomUUID();
    private final UUID meterId = UUID.randomUUID();
    // Billing day 1, cycle 3 days: Mangsir 2083 closes on Poush 1, opens Mangsir 28 or so.
    private final String close = "2083-09-01";
    private final ReadingDueService.Window open = ReadingDueService.Window.of(close, 1, 3);

    @BeforeEach
    void setUp() {
        Property p = mock(Property.class);
        when(p.getBillingDay()).thenReturn((short) 1);
        when(p.getElectricityBillingMode()).thenReturn(Property.ElectricityBillingMode.SUB_METERED);
        when(properties.findById(propertyId)).thenReturn(Optional.of(p));
        Meter m = mock(Meter.class);
        when(m.getId()).thenReturn(meterId);
        when(m.getMeterType()).thenReturn(Meter.MeterType.TENANT_SUPPLY);
        when(m.getStatus()).thenReturn(Meter.MeterStatus.ACTIVE);
        when(meters.findByPropertyIdAndMeterPurposeAndActiveTrue(propertyId, Meter.MeterPurpose.ELECTRICITY))
                .thenReturn(List.of(m));
        MeterReading first = mock(MeterReading.class);
        when(readings.findLatestConfirmed(meterId)).thenReturn(Optional.of(first));
        when(em.createQuery(anyString(), eq(MeterReading.class))).thenReturn(query);
        when(query.getResultList()).thenReturn(List.of());
        when(tasks.saveAndFlush(any())).thenAnswer(i -> i.getArgument(0));
    }

    private ReadingTask task() {
        return ReadingTask.builder().propertyId(propertyId).meterId(meterId).kind(ReadingTask.Kind.MONTHLY)
                .moveInBs(close).expiresOnBs(MonthlyTaskService.NEVER).build();
    }

    private MeterReading reading(ReadingStatus status) {
        MeterReading r = MeterReading.builder().meterId(meterId).readingValue(new BigDecimal("120"))
                .readingDateBs(close).status(status).build();
        r.setId(UUID.randomUUID());
        return r;
    }

    @Test
    void nothingOpensBeforeTheCycleStarts() {
        service.sync(propertyId, "2083-08-10");
        verify(tasks, never()).saveAndFlush(any());
    }

    @Test
    void theCycleOpensOneTaskPerMeterEvenAnEmptyOne() {
        when(tasks.findFirstByMeterIdAndKindAndMoveInBs(meterId, ReadingTask.Kind.MONTHLY, close))
                .thenReturn(Optional.empty());
        service.sync(propertyId, close);
        verify(tasks).saveAndFlush(argThat((ReadingTask t) -> t.getKind() == ReadingTask.Kind.MONTHLY
                && close.equals(t.getMoveInBs()) && t.getMembershipId() == null
                && MonthlyTaskService.NEVER.equals(t.getExpiresOnBs())));
    }

    @Test
    void aMeterWithoutItsFirstReadingGetsNoTask() {
        when(readings.findLatestConfirmed(meterId)).thenReturn(Optional.empty());
        service.sync(propertyId, close);
        verify(tasks, never()).saveAndFlush(any());
    }

    @Test
    void theTaskFollowsTheReading() {
        ReadingTask t = task();
        service.refresh(t, open);
        assertThat(t.getStatus()).isEqualTo(Status.OPEN);

        MeterReading waiting = reading(ReadingStatus.PENDING);
        when(query.getResultList()).thenReturn(List.of(waiting));
        service.refresh(t, open);
        assertThat(t.getStatus()).isEqualTo(Status.LOCKED);
        assertThat(t.getReadingId()).isEqualTo(waiting.getId());

        waiting.setStatus(ReadingStatus.CONFIRMED);
        service.refresh(t, open);
        assertThat(t.getStatus()).isEqualTo(Status.DONE);
        assertThat(t.getClosedAt()).isNotNull();
    }

    @Test
    void aRejectedReadingOpensItAgainAndASkipClosesIt() {
        ReadingTask t = task();
        t.setStatus(Status.LOCKED);
        t.setReadingId(UUID.randomUUID());
        service.refresh(t, open);
        assertThat(t.getStatus()).isEqualTo(Status.OPEN);
        assertThat(t.getReadingId()).isNull();

        when(skips.existsByMeterIdAndPeriodCloseBs(meterId, close)).thenReturn(true);
        service.refresh(t, open);
        assertThat(t.getStatus()).isEqualTo(Status.SKIPPED);
    }
}
