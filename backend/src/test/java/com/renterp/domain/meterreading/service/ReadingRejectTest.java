package com.renterp.domain.meterreading.service;

import com.renterp.common.exception.ApiException;
import com.renterp.common.util.BsCalendar;
import com.renterp.domain.auth.entity.User.UserRole;
import com.renterp.domain.auth.security.AccessGuard;
import com.renterp.domain.auth.security.AuthUser;
import com.renterp.domain.file.repository.StoredFileRepository;
import com.renterp.domain.file.service.FileService;
import com.renterp.domain.meter.entity.Meter;
import com.renterp.domain.meter.entity.Meter.MeterPurpose;
import com.renterp.domain.meter.entity.Meter.MeterType;
import com.renterp.domain.meter.entity.Meter.ReadingResponsibility;
import com.renterp.domain.meter.repository.MeterRepository;
import com.renterp.domain.meter.repository.MeterRoomCoverageRepository;
import com.renterp.domain.meterreading.dto.ReadingDueResponse;
import com.renterp.domain.meterreading.dto.RejectReadingRequest;
import com.renterp.domain.meterreading.entity.MeterReading;
import com.renterp.domain.meterreading.entity.MeterReading.ReadingStatus;
import com.renterp.domain.meterreading.entity.MeterReading.ReadingType;
import com.renterp.domain.meterreading.entity.MeterReadingRejection;
import com.renterp.domain.meterreading.repository.MeterReadingRejectionRepository;
import com.renterp.domain.meterreading.repository.MeterReadingRepository;
import com.renterp.domain.meterreading.repository.MeterReadingSkipRepository;
import com.renterp.domain.moveout.entity.MoveOut;
import com.renterp.domain.notification.entity.Notification;
import com.renterp.domain.notification.service.NotificationService;
import com.renterp.domain.property.entity.Property;
import com.renterp.domain.property.repository.PropertyRepository;
import com.renterp.domain.structure.repository.RoomRepository;
import com.renterp.domain.tenancy.entity.TenantProfile;
import com.renterp.domain.tenancy.repository.RoomAssignmentRepository;
import com.renterp.domain.tenancy.repository.TenantProfileRepository;
import com.renterp.domain.tenancy.repository.TenantPropertyMembershipRepository;
import jakarta.persistence.EntityManager;
import jakarta.persistence.TypedQuery;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Batch 37: rejecting a tenant's monthly reading with a reason, and empty meters. */
class ReadingRejectTest {

    private final UUID propertyId = UUID.randomUUID();
    private final UUID meterId = UUID.randomUUID();
    private final UUID readingId = UUID.randomUUID();
    private final UUID tenantUser = UUID.randomUUID();
    private final UUID profileId = UUID.randomUUID();
    private final UUID ownerUser = UUID.randomUUID();
    private final String today = BsCalendar.today();

    private MeterReadingRepository readings;
    private MeterReadingRejectionRepository rejections;
    private MeterReadingService readingService;
    private NotificationService notifier;
    private MeterReading reading;
    private ReadingDueService service;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        readings = mock(MeterReadingRepository.class);
        rejections = mock(MeterReadingRejectionRepository.class);
        readingService = mock(MeterReadingService.class);
        notifier = mock(NotificationService.class);
        AccessGuard guard = mock(AccessGuard.class);
        when(guard.requireUser()).thenReturn(new AuthUser(ownerUser, UUID.randomUUID(), UserRole.LANDLORD));

        MeterRepository meters = mock(MeterRepository.class);
        Meter meter = meter(MeterType.TENANT_SUPPLY, ReadingResponsibility.FIRST_SUBMISSION_WINS);
        when(meters.findById(meterId)).thenReturn(Optional.of(meter));

        PropertyRepository properties = mock(PropertyRepository.class);
        Property p = mock(Property.class);
        when(p.getBillingDay()).thenReturn((short) 1);
        when(properties.findById(propertyId)).thenReturn(Optional.of(p));

        TenantProfileRepository profiles = mock(TenantProfileRepository.class);
        TenantProfile profile = mock(TenantProfile.class);
        when(profile.getId()).thenReturn(profileId);
        when(profiles.findByUserId(tenantUser)).thenReturn(Optional.of(profile));

        reading = mock(MeterReading.class);
        when(reading.getId()).thenReturn(readingId);
        when(reading.getMeterId()).thenReturn(meterId);
        when(reading.getReadingType()).thenReturn(ReadingType.BILLING_RUN);
        when(reading.getStatus()).thenReturn(ReadingStatus.PENDING);
        when(reading.getReadingValue()).thenReturn(new BigDecimal("1650.00"));
        when(reading.getReadingDateBs()).thenReturn(today);
        when(reading.getPhotoUrl()).thenReturn("/api/v1/files/f1/content");
        when(reading.getSubmittedBy()).thenReturn(tenantUser);
        when(readings.findById(readingId)).thenReturn(Optional.of(reading));

        EntityManager em = mock(EntityManager.class);
        TypedQuery<MeterReading> q = mock(TypedQuery.class);
        when(em.createQuery(anyString(), eq(MeterReading.class))).thenReturn(q);
        when(q.setParameter(anyString(), any())).thenReturn(q);
        when(q.setMaxResults(anyInt())).thenReturn(q);
        when(q.getResultStream()).thenReturn(Stream.empty());
        // Batch 38 (CR-60): no Path C move-out closes this period's reading.
        TypedQuery<MoveOut> moveOutQuery = mock(TypedQuery.class);
        when(em.createQuery(anyString(), eq(MoveOut.class))).thenReturn(moveOutQuery);
        when(moveOutQuery.setParameter(anyString(), any())).thenReturn(moveOutQuery);
        when(moveOutQuery.getResultList()).thenReturn(java.util.List.of());

        service = new ReadingDueService(rejections, mock(MeterReadingSkipRepository.class), guard, meters,
                mock(MeterRoomCoverageRepository.class), readings, readingService, mock(RoomRepository.class),
                profiles, mock(TenantPropertyMembershipRepository.class), mock(RoomAssignmentRepository.class),
                mock(StoredFileRepository.class), em, notifier, properties, mock(FileService.class));
    }

    private Meter meter(MeterType type, ReadingResponsibility who) {
        Meter m = mock(Meter.class);
        when(m.getId()).thenReturn(meterId);
        when(m.getPropertyId()).thenReturn(propertyId);
        when(m.getLabel()).thenReturn("Sub 1");
        when(m.getMeterType()).thenReturn(type);
        when(m.getMeterPurpose()).thenReturn(MeterPurpose.ELECTRICITY);
        when(m.getReadingResponsibility()).thenReturn(who);
        return m;
    }

    private static RejectReadingRequest reason(String text) {
        RejectReadingRequest r = new RejectReadingRequest();
        r.setReason(text);
        return r;
    }

    @Test
    void rejectingKeepsTheReasonRemovesTheReadingAndTellsTheTenant() {
        ReadingDueResponse row = service.reject(readingId, reason("  Photo is blurry  "));

        ArgumentCaptor<MeterReadingRejection> saved = ArgumentCaptor.forClass(MeterReadingRejection.class);
        verify(rejections).save(saved.capture());
        MeterReadingRejection r = saved.getValue();
        assertThat(r.getReason()).isEqualTo("Photo is blurry");
        assertThat(r.getReadingValue()).isEqualByComparingTo("1650");
        assertThat(r.getSubmittedBy()).isEqualTo(tenantUser);
        assertThat(r.getRejectedBy()).isEqualTo(ownerUser);
        assertThat(r.getPeriodCloseBs()).isEqualTo(BsCalendar.readingWindowOf(today, 1)[1]);

        verify(readingService).discardPendingReading(readingId);
        verify(notifier).toProfile(eq(profileId), eq(propertyId), eq(Notification.Type.READING_REJECTED),
                contains("Photo is blurry"), eq("METER"), eq(meterId));
        // The slot is open again for a new reading.
        assertThat(row.thisMonth()).isEqualTo("NONE");
    }

    @Test
    void aConfirmedReadingCannotBeRejected() {
        when(reading.getStatus()).thenReturn(ReadingStatus.CONFIRMED);
        assertThatThrownBy(() -> service.reject(readingId, reason("Wrong")))
                .isInstanceOf(ApiException.class)
                .extracting(e -> ((ApiException) e).getCode()).isEqualTo("READING_NOT_PENDING");
        verify(readingService, never()).discardPendingReading(any());
        verify(rejections, never()).save(any());
    }

    @Test
    void onlyAMonthlyReadingIsRejectedHere() {
        when(reading.getReadingType()).thenReturn(ReadingType.TENANT_JOIN);
        assertThatThrownBy(() -> service.reject(readingId, reason("Wrong")))
                .isInstanceOf(ApiException.class)
                .extracting(e -> ((ApiException) e).getCode()).isEqualTo("NOT_A_MONTHLY_READING");
    }

    @Test
    void anOwnersOwnReadingIsRejectedWithoutANotice() {
        when(reading.getSubmittedBy()).thenReturn(null);
        service.reject(readingId, reason("Typed wrong"));
        verify(readingService).discardPendingReading(readingId);
        verify(notifier, never()).toProfile(any(), any(), any(), any(), any(), any());
    }

    // ── Empty meters ─────────────────────────────────────────────────────────

    private final UUID roomA = UUID.randomUUID();
    private final UUID roomB = UUID.randomUUID();

    @Test
    void aSharedMeterWithNoTenantInItsRoomsIsEmpty() {
        Meter m = meter(MeterType.TENANT_SUPPLY, ReadingResponsibility.FIRST_SUBMISSION_WINS);
        assertThat(ReadingDueService.isVacant(m, Set.of(), Set.of(), Set.of(roomA, roomB))).isTrue();
        assertThat(ReadingDueService.isVacant(m, Set.of(roomB), Set.of(), Set.of(roomA, roomB))).isFalse();
    }

    @Test
    void aDesignatedMeterIsEmptyOnceItsTenantHasLeft() {
        UUID tenant = UUID.randomUUID();
        Meter m = meter(MeterType.TENANT_SUPPLY, ReadingResponsibility.DESIGNATED_TENANT);
        when(m.getDesignatedTenantId()).thenReturn(tenant);
        assertThat(ReadingDueService.isVacant(m, Set.of(), Set.of(tenant), Set.of(roomA))).isFalse();
        assertThat(ReadingDueService.isVacant(m, Set.of(roomA), Set.of(), Set.of(roomA))).isTrue();
    }

    @Test
    void meterTheOwnerAlwaysReadsAreNotMarkedEmpty() {
        assertThat(ReadingDueService.isVacant(meter(MeterType.MAIN, ReadingResponsibility.LANDLORD_ONLY),
                Set.of(), Set.of(), Set.of())).isFalse();
        assertThat(ReadingDueService.isVacant(
                meter(MeterType.TENANT_SUPPLY, ReadingResponsibility.LANDLORD_ONLY),
                Set.of(), Set.of(), Set.of(roomA))).isFalse();
    }
}
