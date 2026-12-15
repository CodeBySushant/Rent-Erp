package com.renterp.domain.moveout.service;

import com.renterp.common.exception.ApiException;
import com.renterp.common.util.BsCalendar;
import com.renterp.domain.auth.entity.User.UserRole;
import com.renterp.domain.auth.security.AccessGuard;
import com.renterp.domain.auth.security.AuthUser;
import com.renterp.domain.billing.repository.TenantBillRepository;
import com.renterp.domain.meterreading.service.ReadingTaskService;
import com.renterp.domain.moveout.dto.ForceVacateRequest;
import com.renterp.domain.moveout.dto.MoveOutNoticeRequest;
import com.renterp.domain.moveout.dto.MoveOutResponse;
import com.renterp.domain.moveout.entity.MoveOut;
import com.renterp.domain.moveout.repository.MoveOutRepository;
import com.renterp.domain.notification.service.NotificationService;
import com.renterp.domain.property.entity.Property;
import com.renterp.domain.property.repository.PropertyRepository;
import com.renterp.domain.structure.repository.RoomRepository;
import com.renterp.domain.tenancy.dto.TerminateMembershipRequest;
import com.renterp.domain.tenancy.entity.TenantProfile;
import com.renterp.domain.tenancy.entity.TenantPropertyMembership;
import com.renterp.domain.tenancy.entity.TenantPropertyMembership.MembershipStatus;
import com.renterp.domain.tenancy.repository.RoomAssignmentRepository;
import com.renterp.domain.tenancy.repository.TenantProfileRepository;
import com.renterp.domain.tenancy.repository.TenantPropertyMembershipRepository;
import com.renterp.domain.tenancy.service.MembershipService;
import com.renterp.domain.tenantfinance.repository.TenantDepositRepository;
import com.renterp.domain.tenantfinance.service.AdvanceLedgerService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Batch 38: tenant request and Force Vacate (CR-22, CR-47). */
class MoveOutServiceTest {

    private final UUID ownerUser = UUID.randomUUID();
    private final UUID tenantUser = UUID.randomUUID();
    private final UUID membershipId = UUID.randomUUID();
    private final UUID propertyId = UUID.randomUUID();
    private final UUID profileId = UUID.randomUUID();
    private final String today = BsCalendar.today();

    private MoveOutRepository moveOuts;
    private MembershipService membershipService;
    private AccessGuard guard;
    private TenantPropertyMembership membership;
    private MoveOutService service;

    @BeforeEach
    void setUp() {
        moveOuts = mock(MoveOutRepository.class);
        when(moveOuts.save(any(MoveOut.class))).thenAnswer(i -> i.getArgument(0));
        when(moveOuts.saveAndFlush(any(MoveOut.class))).thenAnswer(i -> i.getArgument(0));
        when(moveOuts.findFirstByMembershipIdAndStatusIn(eq(membershipId), any())).thenReturn(Optional.empty());

        membership = mock(TenantPropertyMembership.class);
        when(membership.getId()).thenReturn(membershipId);
        when(membership.getPropertyId()).thenReturn(propertyId);
        when(membership.getTenantProfileId()).thenReturn(profileId);
        when(membership.getStatus()).thenReturn(MembershipStatus.ACTIVE);
        when(membership.getStartedAtBs()).thenReturn("2080-01-01");
        TenantPropertyMembershipRepository memberships = mock(TenantPropertyMembershipRepository.class);
        when(memberships.findById(membershipId)).thenReturn(Optional.of(membership));

        TenantProfile profile = mock(TenantProfile.class);
        when(profile.getUserId()).thenReturn(tenantUser);
        when(profile.getFullName()).thenReturn("Sita");
        TenantProfileRepository profiles = mock(TenantProfileRepository.class);
        when(profiles.findById(profileId)).thenReturn(Optional.of(profile));

        Property p = mock(Property.class);
        when(p.getVacancyNoticePeriodDays()).thenReturn((short) 30);
        when(p.getMoveDayTaskDays()).thenReturn((short) 2);
        PropertyRepository properties = mock(PropertyRepository.class);
        when(properties.findById(propertyId)).thenReturn(Optional.of(p));

        guard = mock(AccessGuard.class);
        membershipService = mock(MembershipService.class);
        SettlementService settlements = mock(SettlementService.class);
        when(settlements.leaverMeters(any(), any())).thenReturn(List.of());
        when(settlements.liveBill(any())).thenReturn(Optional.empty());
        AdvanceLedgerService advance = mock(AdvanceLedgerService.class);
        when(advance.available(any())).thenReturn(BigDecimal.ZERO);

        service = new MoveOutService(moveOuts, memberships, profiles, properties, mock(TenantBillRepository.class),
                mock(TenantDepositRepository.class), membershipService, mock(RoomAssignmentRepository.class),
                mock(RoomRepository.class), guard, mock(NotificationService.class), advance,
                mock(ReadingTaskService.class), settlements);
    }

    private void as(UUID user, UserRole role) {
        when(guard.requireUser()).thenReturn(new AuthUser(user, UUID.randomUUID(), role));
    }

    private static ForceVacateRequest force(String date, boolean replace) {
        ForceVacateRequest r = new ForceVacateRequest();
        r.setVacateBs(date);
        r.setReason("Rent unpaid for 3 months");
        r.setReplaceExisting(replace);
        return r;
    }

    @Test
    void aTenantRequestWaitsForTheOwnerAndShowsTheShortfall() {
        as(tenantUser, UserRole.TENANT);
        MoveOutNoticeRequest req = new MoveOutNoticeRequest();
        req.setPlannedMoveOutBs(BsCalendar.addDays(today, 10));
        MoveOutResponse r = service.giveNotice(membershipId, req);
        assertThat(r.status()).isEqualTo("NOTICE_GIVEN");
        assertThat(r.noticeShortfallDays()).isEqualTo(20);
        assertThat(r.path()).isNull();
        assertThat(r.kind()).isEqualTo("REQUEST");
    }

    @Test
    void aTenantCannotAskForAPastDate() {
        as(tenantUser, UserRole.TENANT);
        MoveOutNoticeRequest req = new MoveOutNoticeRequest();
        req.setPlannedMoveOutBs(BsCalendar.addDays(today, -1));
        assertThatThrownBy(() -> service.giveNotice(membershipId, req))
                .isInstanceOf(ApiException.class)
                .extracting(e -> ((ApiException) e).getCode()).isEqualTo("DATE_IN_PAST");
    }

    @Test
    void forceVacateWithAPastDateIsPathAAndEndsTheTenancyNow() {
        as(ownerUser, UserRole.LANDLORD);
        String past = BsCalendar.addDays(today, -5);
        MoveOutResponse r = service.forceVacate(membershipId, force(past, false));
        assertThat(r.kind()).isEqualTo("FORCE_VACATE");
        assertThat(r.path()).isEqualTo("A");
        assertThat(r.status()).isEqualTo("VACATED");
        ArgumentCaptor<TerminateMembershipRequest> t = ArgumentCaptor.forClass(TerminateMembershipRequest.class);
        verify(membershipService).terminate(eq(membershipId), t.capture());
        assertThat(t.getValue().getEndedAtBs()).isEqualTo(past);
    }

    @Test
    void forceVacateOnACycleEndIsPathC() {
        as(ownerUser, UserRole.LANDLORD);
        String end = MoveOutRules.listedCycleEnds(today).get(1);
        MoveOutResponse r = service.forceVacate(membershipId, force(end, false));
        assertThat(r.path()).isEqualTo("C");
        assertThat(r.status()).isEqualTo("APPROVED");
        verify(membershipService, never()).terminate(any(), any());
    }

    @Test
    void forceVacateWarnsWhenAMoveOutIsOpen_thenReplacesIt() {
        as(ownerUser, UserRole.LANDLORD);
        MoveOut open = MoveOut.builder().id(UUID.randomUUID()).membershipId(membershipId).propertyId(propertyId)
                .status(MoveOut.Status.NOTICE_GIVEN).plannedMoveOutBs(BsCalendar.addDays(today, 40))
                .noticeDateBs(today).requestedBy(tenantUser).requestedByTenant(true).build();
        when(moveOuts.findFirstByMembershipIdAndStatusIn(eq(membershipId), any())).thenReturn(Optional.of(open));
        when(moveOuts.findByIdForUpdate(open.getId())).thenReturn(Optional.of(open));
        String date = BsCalendar.addDays(today, 3);

        assertThatThrownBy(() -> service.forceVacate(membershipId, force(date, false)))
                .isInstanceOf(ApiException.class)
                .extracting(e -> ((ApiException) e).getCode()).isEqualTo("VACATE_IN_PROGRESS");

        MoveOutResponse r = service.forceVacate(membershipId, force(date, true));
        assertThat(open.getStatus()).isEqualTo(MoveOut.Status.REPLACED);
        assertThat(r.kind()).isEqualTo("FORCE_VACATE");
        assertThat(r.plannedMoveOutBs()).isEqualTo(date);
    }

    @Test
    void forceVacateBeforeTheTenantMovedInIsRefused() {
        as(ownerUser, UserRole.LANDLORD);
        assertThatThrownBy(() -> service.forceVacate(membershipId, force("2079-12-01", false)))
                .isInstanceOf(ApiException.class)
                .extracting(e -> ((ApiException) e).getCode()).isEqualTo("INVALID_DATE");
    }
}
