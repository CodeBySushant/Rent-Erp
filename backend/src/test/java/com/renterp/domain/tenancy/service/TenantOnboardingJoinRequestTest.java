package com.renterp.domain.tenancy.service;

import com.renterp.common.exception.ApiException;
import com.renterp.domain.auth.repository.UserRepository;
import com.renterp.domain.property.entity.Property;
import com.renterp.domain.property.repository.PropertyRepository;
import com.renterp.domain.structure.entity.Floor;
import com.renterp.domain.structure.entity.Room;
import com.renterp.domain.structure.repository.FloorRepository;
import com.renterp.domain.structure.repository.RoomRepository;
import com.renterp.domain.tenancy.dto.AddTenantRequest;
import com.renterp.domain.tenancy.dto.AddTenantResponse;
import com.renterp.domain.tenancy.dto.RoomAssignmentResponse;
import com.renterp.domain.tenancy.entity.JoinRequest;
import com.renterp.domain.tenancy.entity.TenantPropertyMembership;
import com.renterp.domain.tenancy.repository.RoomAssignmentRepository;
import com.renterp.domain.tenancy.repository.TenantPropertyMembershipRepository;
import com.renterp.domain.tenantfinance.service.TenantAdvanceRentService;
import com.renterp.domain.tenantfinance.service.TenantDepositService;
import com.renterp.domain.tenantfinance.service.TenantOpeningBalanceService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Approving a join request through Add Tenant (owner, 30 Nov). */
class TenantOnboardingJoinRequestTest {

    private final UUID propertyId = UUID.randomUUID();
    private final UUID floorId = UUID.randomUUID();
    private final UUID tenantProfileId = UUID.randomUUID();

    private RoomRepository rooms;
    private RoomAssignmentRepository assignments;
    private TenantPropertyMembershipRepository memberships;
    private TenantProfileService profiles;
    private MembershipService membershipService;
    private UserRepository users;
    private JoinRequestService joinRequests;
    private TenantOnboardingService service;
    private TenantPropertyMembership membership;
    private JoinRequest jr;

    @BeforeEach
    void setUp() {
        PropertyRepository properties = mock(PropertyRepository.class);
        FloorRepository floors = mock(FloorRepository.class);
        rooms = mock(RoomRepository.class);
        assignments = mock(RoomAssignmentRepository.class);
        memberships = mock(TenantPropertyMembershipRepository.class);
        profiles = mock(TenantProfileService.class);
        membershipService = mock(MembershipService.class);
        users = mock(UserRepository.class);
        joinRequests = mock(JoinRequestService.class);
        service = new TenantOnboardingService(properties, rooms, floors, assignments, memberships,
                profiles, membershipService, mock(TenantDepositService.class),
                mock(TenantAdvanceRentService.class), mock(TenantOpeningBalanceService.class), users,
                mock(TenantProfileLinker.class), joinRequests,
                mock(com.renterp.domain.charge.service.TenantChargeService.class));

        Property property = new Property();
        property.setId(propertyId);
        property.setActive(true);
        when(properties.findById(propertyId)).thenReturn(Optional.of(property));
        Floor floor = new Floor();
        floor.setId(floorId);
        floor.setPropertyId(propertyId);
        floor.setActive(true);
        when(floors.findById(floorId)).thenReturn(Optional.of(floor));

        membership = new TenantPropertyMembership();
        membership.setId(UUID.randomUUID());
        when(membershipService.createInternal(any(), eq(propertyId), anyString(), any(), any()))
                .thenReturn(membership);
        when(membershipService.assignRoom(any(), any())).thenAnswer(inv -> {
            RoomAssignmentResponse r = mock(RoomAssignmentResponse.class);
            when(r.getId()).thenReturn(UUID.randomUUID());
            return r;
        });

        jr = JoinRequest.builder().tenantProfileId(tenantProfileId).propertyId(propertyId).build();
        jr.setId(UUID.randomUUID());
        when(joinRequests.claimForOnboarding(jr.getId(), propertyId))
                .thenReturn(new JoinRequestService.Claim(jr, tenantProfileId, "9841000099"));
    }

    private UUID room() {
        Room r = new Room();
        r.setId(UUID.randomUUID());
        r.setFloorId(floorId);
        r.setName("A101");
        r.setActive(true);
        when(rooms.findByIdForUpdate(r.getId())).thenReturn(Optional.of(r));
        when(assignments.findFirstByRoomIdAndEffectiveToBsIsNull(r.getId())).thenReturn(Optional.empty());
        return r.getId();
    }

    private AddTenantRequest request() {
        AddTenantRequest req = new AddTenantRequest();
        req.setFullName("Sita Sharma");
        req.setPhone("9841000099");
        req.setRoomIds(List.of(room()));
        req.setMoveInDateBs("2083-08-20");
        req.setMonthlyRent(new BigDecimal("10000"));
        req.setJoinRequestId(jr.getId());
        return req;
    }

    @Test
    void tenancyGoesOnTheRequestersProfileAndTheRequestIsAccepted() {
        AddTenantResponse res = service.addTenant(propertyId, request());

        assertEquals(tenantProfileId, res.tenantProfileId());
        verify(membershipService).createInternal(eq(tenantProfileId), eq(propertyId), eq("2083-08-20"),
                any(), eq(jr.getId()));
        verify(profiles, never()).createProfile(any());
        verify(users, never()).findByPhoneAndActiveTrue(anyString());
        verify(joinRequests).completeAccepted(jr, membership.getId(), "2083-08-20");
    }

    @Test
    void theTenantsOwnPhoneIsCheckedEvenIfTheFormSaysOtherwise() {
        AddTenantRequest req = request();
        req.setPhone("9812345678");
        when(memberships.countByPhoneAtProperty(eq("9841000099"), eq(propertyId), any())).thenReturn(1L);

        ApiException e = assertThrows(ApiException.class, () -> service.addTenant(propertyId, req));
        assertEquals("TENANT_ALREADY_ACTIVE", e.getCode());
        verify(joinRequests, never()).completeAccepted(any(), any(), any());
    }

    @Test
    void aClosedRequestStopsBeforeAnythingIsWritten() {
        AddTenantRequest req = request();
        when(joinRequests.claimForOnboarding(jr.getId(), propertyId))
                .thenThrow(ApiException.conflict("JOIN_REQUEST_CLOSED", "This request is already accepted."));

        ApiException e = assertThrows(ApiException.class, () -> service.addTenant(propertyId, req));
        assertEquals("JOIN_REQUEST_CLOSED", e.getCode());
        verify(membershipService, never()).createInternal(any(), any(), any(), any(), any());
    }

    @Test
    void withoutAJoinRequestAddTenantIsUnchanged() {
        AddTenantRequest req = request();
        req.setJoinRequestId(null);
        when(users.findByPhoneAndActiveTrue(anyString())).thenReturn(Optional.empty());
        com.renterp.domain.tenancy.dto.TenantProfileResponse created =
                mock(com.renterp.domain.tenancy.dto.TenantProfileResponse.class);
        when(created.getId()).thenReturn(UUID.randomUUID());
        when(profiles.createProfile(any())).thenReturn(created);

        service.addTenant(propertyId, req);

        verify(joinRequests, never()).claimForOnboarding(any(), any());
        verify(profiles).createProfile(any());
    }
}
