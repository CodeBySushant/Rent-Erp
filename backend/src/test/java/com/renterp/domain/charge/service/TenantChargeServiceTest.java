package com.renterp.domain.charge.service;

import com.renterp.common.exception.ApiException;
import com.renterp.domain.charge.dto.TenantChargeResponse;
import com.renterp.domain.charge.entity.ChargeTemplate;
import com.renterp.domain.charge.entity.MembershipChargeExclusion;
import com.renterp.domain.charge.repository.ChargeTemplateRepository;
import com.renterp.domain.charge.repository.MembershipChargeExclusionRepository;
import com.renterp.domain.tenancy.entity.TenantPropertyMembership;
import com.renterp.domain.tenancy.repository.TenantPropertyMembershipRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Per-tenant applicable charges (V35). */
class TenantChargeServiceTest {

    private final UUID propertyId = UUID.randomUUID();
    private final UUID mid = UUID.randomUUID();
    private MembershipChargeExclusionRepository exclusions;
    private ChargeTemplateRepository charges;
    private TenantChargeService service;
    private ChargeTemplate garbage;
    private ChargeTemplate internet;

    @BeforeEach
    void setUp() {
        exclusions = mock(MembershipChargeExclusionRepository.class);
        charges = mock(ChargeTemplateRepository.class);
        TenantPropertyMembershipRepository memberships = mock(TenantPropertyMembershipRepository.class);
        service = new TenantChargeService(exclusions, charges, memberships);

        TenantPropertyMembership m = new TenantPropertyMembership();
        m.setId(mid);
        m.setPropertyId(propertyId);
        when(memberships.findById(mid)).thenReturn(Optional.of(m));

        garbage = charge("Garbage", propertyId, ChargeTemplate.SplitBasis.SHARED);
        internet = charge("Internet", propertyId, ChargeTemplate.SplitBasis.FIXED_PER_TENANT);
        when(charges.findByPropertyIdAndActiveTrue(propertyId)).thenReturn(List.of(internet, garbage));
    }

    private ChargeTemplate charge(String name, UUID property, ChargeTemplate.SplitBasis basis) {
        ChargeTemplate c = new ChargeTemplate();
        c.setId(UUID.randomUUID());
        c.setPropertyId(property);
        c.setName(name);
        c.setAmount(new BigDecimal("500"));
        c.setSplitBasis(basis);
        c.setActive(true);
        when(charges.findById(c.getId())).thenReturn(Optional.of(c));
        return c;
    }

    @Test
    void everyChargeAppliesUntilTurnedOff() {
        when(exclusions.findByMembershipId(mid)).thenReturn(List.of());
        List<TenantChargeResponse> list = service.list(mid);
        assertEquals(List.of("Garbage", "Internet"), list.stream().map(TenantChargeResponse::name).toList());
        assertTrue(list.stream().allMatch(TenantChargeResponse::applies));
    }

    @Test
    void anExcludedChargeShowsAsNotApplying() {
        when(exclusions.findByMembershipId(mid)).thenReturn(List.of(
                MembershipChargeExclusion.builder().membershipId(mid).chargeTemplateId(internet.getId()).build()));
        Map<String, Boolean> applies = new HashMap<>();
        service.list(mid).forEach(c -> applies.put(c.name(), c.applies()));
        assertEquals(Map.of("Garbage", true, "Internet", false), applies);
    }

    @Test
    void setReplacesTheExclusions() {
        when(exclusions.findByMembershipId(mid)).thenReturn(List.of());
        service.set(mid, List.of(internet.getId(), internet.getId()));
        verify(exclusions).deleteByMembershipId(mid);
        ArgumentCaptor<MembershipChargeExclusion> cap = ArgumentCaptor.forClass(MembershipChargeExclusion.class);
        verify(exclusions, times(1)).save(cap.capture());
        assertEquals(internet.getId(), cap.getValue().getChargeTemplateId());
    }

    @Test
    void aChargeOfAnotherPropertyIsRefused() {
        ChargeTemplate other = charge("Water", UUID.randomUUID(), ChargeTemplate.SplitBasis.SHARED);
        ApiException e = assertThrows(ApiException.class, () -> service.set(mid, List.of(other.getId())));
        assertEquals("CHARGE_OTHER_PROPERTY", e.getCode());
        verify(exclusions, never()).deleteByMembershipId(any());
    }

    @Test
    void exclusionsAreGroupedForBilling() {
        UUID other = UUID.randomUUID();
        when(exclusions.findByMembershipIdIn(List.of(mid, other))).thenReturn(List.of(
                MembershipChargeExclusion.builder().membershipId(mid).chargeTemplateId(garbage.getId()).build()));
        Map<UUID, Set<UUID>> byMember = service.exclusionsFor(List.of(mid, other));
        assertEquals(Set.of(garbage.getId()), byMember.get(mid));
        assertNull(byMember.get(other));
        assertTrue(service.exclusionsFor(List.of()).isEmpty());
    }
}
