package com.renterp.domain.meterreading.service;

import com.renterp.common.util.BsCalendar;
import com.renterp.domain.auth.security.AccessGuard;
import com.renterp.domain.auth.security.ResourceAccess;
import com.renterp.domain.file.repository.StoredFileRepository;
import com.renterp.domain.file.service.FileService;
import com.renterp.domain.meter.entity.Meter;
import com.renterp.domain.meter.entity.MeterRoomCoverage;
import com.renterp.domain.meter.repository.MeterRepository;
import com.renterp.domain.meter.repository.MeterRoomCoverageRepository;
import com.renterp.domain.meterreading.entity.MeterReading;
import com.renterp.domain.meterreading.entity.ReadingTask;
import com.renterp.domain.meterreading.entity.ReadingTask.Status;
import com.renterp.domain.meterreading.repository.MeterReadingRepository;
import com.renterp.domain.meterreading.repository.MeterReadingSkipRepository;
import com.renterp.domain.meterreading.repository.ReadingTaskRepository;
import com.renterp.domain.notification.service.NotificationService;
import com.renterp.domain.property.entity.Property;
import com.renterp.domain.property.repository.PropertyRepository;
import com.renterp.domain.structure.repository.RoomRepository;
import com.renterp.domain.tenancy.repository.TenantProfileRepository;
import com.renterp.domain.tenancy.repository.TenantPropertyMembershipRepository;
import jakarta.persistence.EntityManager;
import jakarta.persistence.TypedQuery;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.Pageable;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Batch 36: "Update skipped meter reading" tasks at move-in (CR-51, CR-59, CR-62, MTR-079). */
class ReadingTaskServiceTest {

    private final UUID propertyId = UUID.randomUUID();
    private final UUID meterId = UUID.randomUUID();
    private final UUID roomId = UUID.randomUUID();
    private final UUID membershipId = UUID.randomUUID();
    private final String today = BsCalendar.today();
    private final String lastClose = BsCalendar.readingWindowOf(today, 1)[0];

    private ReadingTaskRepository tasks;
    private MeterReadingSkipRepository skips;
    private MeterReadingRepository readings;
    private ReadingTaskService service;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        tasks = mock(ReadingTaskRepository.class);
        skips = mock(MeterReadingSkipRepository.class);
        readings = mock(MeterReadingRepository.class);
        MeterRepository meters = mock(MeterRepository.class);
        MeterRoomCoverageRepository coverage = mock(MeterRoomCoverageRepository.class);
        PropertyRepository properties = mock(PropertyRepository.class);
        EntityManager em = mock(EntityManager.class);

        Property p = mock(Property.class);
        when(p.getBillingDay()).thenReturn((short) 1);
        when(properties.findById(propertyId)).thenReturn(Optional.of(p));

        Meter meter = mock(Meter.class);
        when(meter.getId()).thenReturn(meterId);
        when(meter.getLabel()).thenReturn("Sub 1");
        TypedQuery<Meter> q = mock(TypedQuery.class);
        when(em.createQuery(anyString(), eq(Meter.class))).thenReturn(q);
        when(q.setParameter(anyString(), any())).thenReturn(q);
        when(q.getResultList()).thenReturn(List.of(meter));

        MeterRoomCoverage cov = mock(MeterRoomCoverage.class);
        when(cov.getRoomId()).thenReturn(roomId);
        when(coverage.findActiveAsOf(eq(meterId), anyString())).thenReturn(List.of(cov));

        when(tasks.saveAndFlush(any(ReadingTask.class))).thenAnswer(i -> {
            ReadingTask t = i.getArgument(0);
            if (t.getId() == null) {
                t.setId(UUID.randomUUID());
            }
            return t;
        });
        when(tasks.findFirstByMeterIdAndKindAndStatusIn(eq(meterId), eq(ReadingTask.Kind.MOVE_IN_SKIPPED), any())).thenReturn(Optional.empty());

        service = new ReadingTaskService(tasks, skips, readings, mock(MeterReadingService.class), meters, coverage,
                properties, mock(TenantPropertyMembershipRepository.class), mock(TenantProfileRepository.class),
                mock(RoomRepository.class), mock(StoredFileRepository.class), mock(FileService.class),
                mock(AccessGuard.class), mock(ResourceAccess.class), mock(NotificationService.class), em);
    }

    private void lastReadingOn(String dateBs) {
        MeterReading r = mock(MeterReading.class);
        when(r.getReadingDateBs()).thenReturn(dateBs);
        when(readings.findLatestConfirmedOnOrBefore(eq(meterId), anyString(), any(Pageable.class)))
                .thenReturn(List.of(r));
    }

    @Test
    void aMeterReadLastCycleGetsNoTask() {
        when(skips.existsByMeterIdAndPeriodCloseBs(meterId, lastClose)).thenReturn(false);
        assertThat(service.openForMoveIn(propertyId, membershipId, List.of(roomId), today)).isEmpty();
        verify(tasks, never()).saveAndFlush(any());
    }

    @Test
    void aSkippedMeterGetsATaskThatExpiresWhenTheNextMonthlyReadingOpens() {
        when(skips.existsByMeterIdAndPeriodCloseBs(meterId, lastClose)).thenReturn(true);
        lastReadingOn(BsCalendar.addDays(lastClose, -40));
        List<ReadingTask> opened = service.openForMoveIn(propertyId, membershipId, List.of(roomId), today);
        assertThat(opened).hasSize(1);
        ReadingTask t = opened.get(0);
        assertThat(t.getStatus()).isEqualTo(Status.OPEN);
        assertThat(t.getKind()).isEqualTo(ReadingTask.Kind.MOVE_IN_SKIPPED);
        assertThat(t.getMoveInBs()).isEqualTo(today);
        assertThat(t.getExpiresOnBs()).isEqualTo(ReadingTaskService.expiresFor(today, 1));
        assertThat(t.getExpiresOnBs()).isGreaterThan(today);
    }

    @Test
    void aReadingTakenSinceTheSkipMeansNoTask() {
        when(skips.existsByMeterIdAndPeriodCloseBs(meterId, lastClose)).thenReturn(true);
        lastReadingOn(today);   // e.g. a closing or room-change reading after the skipped month (CR-59)
        assertThat(service.openForMoveIn(propertyId, membershipId, List.of(roomId), today)).isEmpty();
    }

    @Test
    void aSecondNewcomerReplacesAnUntouchedTask() {
        when(skips.existsByMeterIdAndPeriodCloseBs(meterId, lastClose)).thenReturn(true);
        lastReadingOn(BsCalendar.addDays(lastClose, -40));
        ReadingTask old = ReadingTask.builder().id(UUID.randomUUID()).meterId(meterId)
                .status(Status.OPEN).build();
        when(tasks.findFirstByMeterIdAndKindAndStatusIn(eq(meterId), eq(ReadingTask.Kind.MOVE_IN_SKIPPED), any())).thenReturn(Optional.of(old));
        List<ReadingTask> opened = service.openForMoveIn(propertyId, membershipId, List.of(roomId), today);
        assertThat(opened).hasSize(1);
        assertThat(old.getStatus()).isEqualTo(Status.REPLACED);
        assertThat(old.getReplacedBy()).isEqualTo(opened.get(0).getId());
        assertThat(old.getClosedAt()).isNotNull();
    }

    @Test
    void aSubmittedReadingIsNotReplaced() {
        when(skips.existsByMeterIdAndPeriodCloseBs(meterId, lastClose)).thenReturn(true);
        lastReadingOn(BsCalendar.addDays(lastClose, -40));
        ReadingTask locked = ReadingTask.builder().id(UUID.randomUUID()).meterId(meterId)
                .status(Status.LOCKED).build();
        when(tasks.findFirstByMeterIdAndKindAndStatusIn(eq(meterId), eq(ReadingTask.Kind.MOVE_IN_SKIPPED), any())).thenReturn(Optional.of(locked));
        assertThat(service.openForMoveIn(propertyId, membershipId, List.of(roomId), today)).isEmpty();
        assertThat(locked.getStatus()).isEqualTo(Status.LOCKED);
    }

    @Test
    void roomsOnAnotherMeterGetNoTask() {
        when(skips.existsByMeterIdAndPeriodCloseBs(meterId, lastClose)).thenReturn(true);
        assertThat(service.openForMoveIn(propertyId, membershipId, List.of(UUID.randomUUID()), today)).isEmpty();
    }

    @Test
    void untouchedTasksExpire() {
        ReadingTask t = ReadingTask.builder().id(UUID.randomUUID()).status(Status.OPEN).expiresOnBs(today).build();
        when(tasks.findOpenDue(today)).thenReturn(List.of(t));
        assertThat(service.expireDue(today)).isEqualTo(1);
        assertThat(t.getStatus()).isEqualTo(Status.EXPIRED);
    }

    @Test
    void expiryIsTheNextMonthlyOpeningAfterTheMoveIn() {
        // Billing day 1: the period runs to the 1st; tenants read from 5 days before it.
        String close = BsCalendar.readingWindowOf(today, 1)[1];
        String opens = BsCalendar.addDays(close, -BsCalendar.READING_WINDOW_DAYS);
        String early = BsCalendar.addDays(opens, -3);
        assertThat(ReadingTaskService.expiresFor(early, 1)).isEqualTo(opens);
        // Moving in once this month's window is open: the next month's opening.
        String nextClose = BsCalendar.readingWindowOf(BsCalendar.addDays(close, 1), 1)[1];
        assertThat(ReadingTaskService.expiresFor(opens, 1))
                .isEqualTo(BsCalendar.addDays(nextClose, -BsCalendar.READING_WINDOW_DAYS));
    }
}
