package com.renterp.domain.tenancy.service;

import com.renterp.common.exception.ApiException;
import com.renterp.common.util.BsCalendar;
import com.renterp.domain.auth.security.AccessGuard;
import com.renterp.domain.auth.security.AuthUser;
import com.renterp.domain.auth.entity.User.UserRole;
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
import com.renterp.domain.meterreading.entity.ReadingTask;
import com.renterp.domain.meterreading.repository.MeterReadingRepository;
import com.renterp.domain.meterreading.repository.ReadingTaskRepository;
import com.renterp.domain.meterreading.service.ReadingTaskService;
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
import com.renterp.domain.tenancy.entity.TenantPropertyMembership;
import com.renterp.domain.tenancy.entity.TenantPropertyMembership.MembershipStatus;
import com.renterp.domain.tenancy.repository.RoomAssignmentRepository;
import com.renterp.domain.tenancy.repository.RoomChangeMeterRepository;
import com.renterp.domain.tenancy.repository.RoomChangeRepository;
import com.renterp.domain.tenancy.repository.TenantPropertyMembershipRepository;
import jakarta.persistence.EntityManager;
import jakarta.persistence.TypedQuery;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Batch 39: room change (CR-45, CR-46, CR-54, CR-63, MR-008). */
@SuppressWarnings("unchecked")
class RoomChangeServiceTest {

    private final UUID propertyId = UUID.randomUUID();
    private final UUID membershipId = UUID.randomUUID();
    private final UUID floorId = UUID.randomUUID();
    private final UUID r101 = UUID.randomUUID();
    private final UUID r102 = UUID.randomUUID();
    private final UUID r202 = UUID.randomUUID();
    private final UUID gfId = UUID.randomUUID();
    private final UUID f1Id = UUID.randomUUID();
    private final Meter gf = meter("GF", gfId);
    private final Meter f1 = meter("F1", f1Id);
    private final String today = BsCalendar.today();

    private RoomAssignmentRepository assignments;
    private MembershipService membershipService;
    private ReadingTaskService readingTasks;
    private RoomChangeMeterRepository changeMeters;
    private TenantBillRepository bills;
    private BillingRunRepository runs;
    private TenantBillAdjustmentRepository adjustments;
    private final List<RoomChangeMeter> savedMeters = new ArrayList<>();
    private RoomChangeService service;

    private static Meter meter(String label, UUID id) {
        Meter m = mock(Meter.class);
        when(m.getId()).thenReturn(id);
        when(m.getLabel()).thenReturn(label);
        return m;
    }

    private Room room(UUID id, String name) {
        Room r = mock(Room.class);
        when(r.getId()).thenReturn(id);
        when(r.getName()).thenReturn(name);
        when(r.getFloorId()).thenReturn(floorId);
        when(r.isActive()).thenReturn(true);
        return r;
    }

    private MeterRoomCoverage cover(UUID roomId) {
        MeterRoomCoverage c = mock(MeterRoomCoverage.class);
        when(c.getRoomId()).thenReturn(roomId);
        return c;
    }

    @BeforeEach
    void setUp() {
        TenantPropertyMembership m = mock(TenantPropertyMembership.class);
        when(m.getId()).thenReturn(membershipId);
        when(m.getPropertyId()).thenReturn(propertyId);
        when(m.getStatus()).thenReturn(MembershipStatus.ACTIVE);
        TenantPropertyMembershipRepository memberships = mock(TenantPropertyMembershipRepository.class);
        when(memberships.findById(membershipId)).thenReturn(Optional.of(m));

        assignments = mock(RoomAssignmentRepository.class);
        // The tenant has 202 (rent 12,000) since long ago.
        RoomAssignment in202 = RoomAssignment.builder().id(UUID.randomUUID()).membershipId(membershipId).roomId(r202)
                .effectiveFromBs("2082-01-01").monthlyRent(new BigDecimal("12000")).build();
        when(assignments.findByMembershipIdAndEffectiveToBsIsNull(membershipId)).thenReturn(List.of(in202));
        when(assignments.findFirstByRoomIdAndEffectiveToBsIsNull(any())).thenReturn(Optional.empty());

        RoomRepository rooms = mock(RoomRepository.class);
        Room room101 = room(r101, "101");
        Room room102 = room(r102, "102");
        Room room202 = room(r202, "202");
        when(rooms.findById(r101)).thenReturn(Optional.of(room101));
        when(rooms.findById(r102)).thenReturn(Optional.of(room102));
        when(rooms.findById(r202)).thenReturn(Optional.of(room202));
        Floor floor = mock(Floor.class);
        when(floor.getPropertyId()).thenReturn(propertyId);
        when(floor.isActive()).thenReturn(true);
        FloorRepository floors = mock(FloorRepository.class);
        when(floors.findById(floorId)).thenReturn(Optional.of(floor));

        membershipService = mock(MembershipService.class);
        when(membershipService.assignRoom(eq(membershipId), any())).thenAnswer(i -> {
            CreateRoomAssignmentRequest r = i.getArgument(1);
            return RoomAssignmentResponse.from(RoomAssignment.builder().id(UUID.randomUUID())
                    .membershipId(membershipId).roomId(r.getRoomId()).effectiveFromBs(r.getEffectiveFromBs())
                    .monthlyRent(r.getMonthlyRent()).build());
        });

        Property p = mock(Property.class);
        when(p.getMoveDayTaskDays()).thenReturn((short) 2);
        PropertyRepository properties = mock(PropertyRepository.class);
        when(properties.findById(propertyId)).thenReturn(Optional.of(p));

        // GF covers 101 and 102; F1 covers 202.
        MeterRoomCoverageRepository coverage = mock(MeterRoomCoverageRepository.class);
        // Built first: a mock made inside when(...) breaks Mockito's stubbing.
        List<MeterRoomCoverage> gfRooms = List.of(cover(r101), cover(r102));
        List<MeterRoomCoverage> f1Rooms = List.of(cover(r202));
        when(coverage.findActiveAsOf(eq(gfId), anyString())).thenReturn(gfRooms);
        when(coverage.findActiveAsOf(eq(f1Id), anyString())).thenReturn(f1Rooms);
        MeterRepository meters = mock(MeterRepository.class);
        when(meters.findById(gfId)).thenReturn(Optional.of(gf));
        when(meters.findById(f1Id)).thenReturn(Optional.of(f1));

        RoomChangeRepository changes = mock(RoomChangeRepository.class);
        when(changes.saveAndFlush(any(RoomChange.class))).thenAnswer(i -> {
            RoomChange rc = i.getArgument(0);
            rc.setId(UUID.randomUUID());
            return rc;
        });
        when(changes.save(any(RoomChange.class))).thenAnswer(i -> i.getArgument(0));
        changeMeters = mock(RoomChangeMeterRepository.class);
        when(changeMeters.save(any(RoomChangeMeter.class))).thenAnswer(i -> {
            RoomChangeMeter row = i.getArgument(0);
            if (!savedMeters.contains(row)) savedMeters.add(row);
            return row;
        });
        when(changeMeters.findByRoomChangeId(any())).thenAnswer(i -> savedMeters);

        readingTasks = mock(ReadingTaskService.class);
        when(readingTasks.openMoveDay(any(), any(), any(), any(), any())).thenAnswer(i -> Optional.of(
                ReadingTask.builder().id(UUID.randomUUID()).meterId(i.getArgument(1)).kind(i.getArgument(4))
                        .status(ReadingTask.Status.OPEN).moveInBs(i.getArgument(3)).build()));
        ReadingTaskRepository tasks = mock(ReadingTaskRepository.class);

        bills = mock(TenantBillRepository.class);
        when(bills.findByMembershipIdAndStatusNot(eq(membershipId), any())).thenReturn(List.of());
        runs = mock(BillingRunRepository.class);
        adjustments = mock(TenantBillAdjustmentRepository.class);

        EntityManager em = mock(EntityManager.class);
        TypedQuery<String> vacate = mock(TypedQuery.class);
        when(vacate.setParameter(anyString(), any())).thenReturn(vacate);
        when(vacate.getResultList()).thenReturn(List.of());
        when(em.createQuery(anyString(), eq(String.class))).thenReturn(vacate);
        TypedQuery<Meter> meterQuery = mock(TypedQuery.class);
        when(meterQuery.setParameter(anyString(), any())).thenReturn(meterQuery);
        when(meterQuery.getResultList()).thenReturn(List.of(f1, gf));
        when(em.createQuery(anyString(), eq(Meter.class))).thenReturn(meterQuery);

        AccessGuard guard = mock(AccessGuard.class);
        when(guard.requireUser()).thenReturn(new AuthUser(UUID.randomUUID(), UUID.randomUUID(), UserRole.LANDLORD));

        service = new RoomChangeService(changes, changeMeters, memberships, assignments, rooms, floors,
                membershipService, properties, meters, coverage, readingTasks, tasks,
                mock(MeterReadingRepository.class), bills, runs, adjustments, mock(NotificationService.class),
                guard, em);
    }

    private RoomChangeRequest req(List<UUID> remove, List<UUID> add, String date, String rent) {
        RoomChangeRequest r = new RoomChangeRequest();
        r.setRemoveRoomIds(remove);
        r.setAddRoomIds(add);
        r.setEffectiveDateBs(date);
        r.setMonthlyRent(rent == null ? null : new BigDecimal(rent));
        return r;
    }

    @Test
    void movingToAnotherMetersRoomReadsBothMetersOnTheMoveDay() {
        String date = BsCalendar.addDays(today, 1);
        RoomChangeResponse r = service.change(membershipId, req(List.of(r202), List.of(r101), date, null));

        assertThat(r.oldRent()).isEqualByComparingTo("12000");
        assertThat(r.newRent()).isEqualByComparingTo("12000");
        assertThat(r.meters()).extracting(RoomChangeResponse.MeterLine::label, RoomChangeResponse.MeterLine::direction)
                .containsExactlyInAnyOrder(org.assertj.core.groups.Tuple.tuple("F1", "LEAVE"),
                        org.assertj.core.groups.Tuple.tuple("GF", "JOIN"));
        // CR-54: tomorrow is within 2 days, so both tasks are open now.
        verify(readingTasks).openMoveDay(propertyId, f1Id, membershipId, date, ReadingTask.Kind.ROOM_CHANGE);
        verify(readingTasks).openMoveDay(propertyId, gfId, membershipId, date, ReadingTask.Kind.ROOM_CHANGE);
    }

    @Test
    void aMeterSharedByOldAndNewRoomsIsNotRead() {
        // Now in 101; moving to 102 on the same GF meter: nothing to read.
        RoomAssignment in101 = RoomAssignment.builder().id(UUID.randomUUID()).membershipId(membershipId).roomId(r101)
                .effectiveFromBs("2082-01-01").monthlyRent(new BigDecimal("9000")).build();
        when(assignments.findByMembershipIdAndEffectiveToBsIsNull(membershipId)).thenReturn(List.of(in101));
        RoomChangeResponse r = service.change(membershipId,
                req(List.of(r101), List.of(r102), BsCalendar.addDays(today, 1), "9500"));
        assertThat(r.meters()).isEmpty();
        verify(readingTasks, never()).openMoveDay(any(), any(), any(), any(), any());
        assertThat(in101.getEffectiveToBs()).isEqualTo(BsCalendar.addDays(today, 1));
    }

    @Test
    void tasksWaitUntilNDaysBeforeTheDate() {
        RoomChangeResponse r = service.change(membershipId,
                req(List.of(r202), List.of(r101), BsCalendar.addDays(today, 10), null));
        verify(readingTasks, never()).openMoveDay(any(), any(), any(), any(), any());
        assertThat(r.meters()).allMatch(l -> l.taskStatus().equals("WAITING"));
        assertThat(r.tasksOpenOnBs()).isEqualTo(BsCalendar.addDays(today, 8));
    }

    @Test
    void addingARoomSplitsTheEditedRentOverAllRooms() {
        service.change(membershipId, req(List.of(), List.of(r101), BsCalendar.addDays(today, 1), "20000"));
        ArgumentCaptor<CreateRoomAssignmentRequest> c = ArgumentCaptor.forClass(CreateRoomAssignmentRequest.class);
        verify(membershipService, org.mockito.Mockito.times(2)).assignRoom(eq(membershipId), c.capture());
        assertThat(c.getAllValues()).extracting(CreateRoomAssignmentRequest::getMonthlyRent)
                .containsExactly(new BigDecimal("10000.00"), new BigDecimal("10000.00"));
    }

    @Test
    void daysAlreadyBilledGetTheRentDifferenceOnTheNextBill() {
        // The month 2083-08 (29 days) was billed at 12,000; the change is on day 20 at 14,900.
        TenantBill b = mock(TenantBill.class);
        when(b.getStatus()).thenReturn(TenantBill.Status.ISSUED);
        UUID runId = UUID.randomUUID();
        when(b.getBillingRunId()).thenReturn(runId);
        when(bills.findByMembershipIdAndStatusNot(eq(membershipId), any())).thenReturn(List.of(b));
        BillingRun run = mock(BillingRun.class);
        when(run.getPeriodStartBs()).thenReturn("2083-08-01");
        when(run.getPeriodEndBs()).thenReturn("2083-08-29");
        when(runs.findById(runId)).thenReturn(Optional.of(run));

        RoomChangeResponse r = service.change(membershipId, req(List.of(r202), List.of(r101), "2083-08-20", "14900"));
        // 10 days (20..29) x 2,900 / 29 = 1,000.
        assertThat(r.rentAdjustment()).isEqualByComparingTo("1000");
        ArgumentCaptor<TenantBillAdjustment> a = ArgumentCaptor.forClass(TenantBillAdjustment.class);
        verify(adjustments).save(a.capture());
        assertThat(a.getValue().getAdjustmentType()).isEqualTo(TenantBillAdjustment.AdjustmentType.CHARGE);
    }

    @Test
    void theTenantKeepsAtLeastOneRoom() {
        assertThatThrownBy(() -> service.change(membershipId,
                req(List.of(r202), List.of(), BsCalendar.addDays(today, 1), null)))
                .isInstanceOf(ApiException.class)
                .extracting(e -> ((ApiException) e).getCode()).isEqualTo("KEEP_ONE_ROOM");
    }

    @Test
    void anOccupiedRoomCannotBeAdded() {
        when(assignments.findFirstByRoomIdAndEffectiveToBsIsNull(r101)).thenReturn(
                Optional.of(RoomAssignment.builder().roomId(r101).build()));
        assertThatThrownBy(() -> service.change(membershipId,
                req(List.of(r202), List.of(r101), BsCalendar.addDays(today, 1), null)))
                .isInstanceOf(ApiException.class)
                .extracting(e -> ((ApiException) e).getCode()).isEqualTo("ROOM_OCCUPIED");
    }

    @Test
    void theDateMustBeAfterTheCurrentRoomStarted() {
        assertThatThrownBy(() -> service.change(membershipId, req(List.of(r202), List.of(r101), "2082-01-01", null)))
                .isInstanceOf(ApiException.class)
                .extracting(e -> ((ApiException) e).getCode()).isEqualTo("INVALID_DATE");
    }
}
