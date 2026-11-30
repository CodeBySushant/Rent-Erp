package com.renterp.domain.charge.service;

import com.renterp.common.exception.ApiException;
import com.renterp.domain.charge.dto.TenantChargeResponse;
import com.renterp.domain.charge.entity.ChargeTemplate;
import com.renterp.domain.charge.entity.MembershipChargeExclusion;
import com.renterp.domain.charge.repository.ChargeTemplateRepository;
import com.renterp.domain.charge.repository.MembershipChargeExclusionRepository;
import com.renterp.domain.tenancy.entity.TenantPropertyMembership;
import com.renterp.domain.tenancy.repository.TenantPropertyMembershipRepository;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;

/**
 * Per-tenant applicable charges (V35). Every active property charge applies
 * to a tenant unless excluded here; billing reads {@link #exclusionsFor}.
 */
@Service
public class TenantChargeService {

    private static final Logger log = LogManager.getLogger(TenantChargeService.class);

    private final MembershipChargeExclusionRepository exclusions;
    private final ChargeTemplateRepository charges;
    private final TenantPropertyMembershipRepository memberships;

    public TenantChargeService(MembershipChargeExclusionRepository exclusions, ChargeTemplateRepository charges,
                               TenantPropertyMembershipRepository memberships) {
        this.exclusions = exclusions;
        this.charges = charges;
        this.memberships = memberships;
    }

    /** The property's active charges, each marked whether it applies to the tenant. */
    @Transactional(readOnly = true)
    public List<TenantChargeResponse> list(UUID membershipId) {
        TenantPropertyMembership m = require(membershipId);
        Set<UUID> off = excludedIds(membershipId);
        return charges.findByPropertyIdAndActiveTrue(m.getPropertyId()).stream()
                .sorted(Comparator.comparing(ChargeTemplate::getName, String.CASE_INSENSITIVE_ORDER))
                .map(c -> new TenantChargeResponse(c.getId(), c.getName(), c.getAmount(),
                        c.getSplitBasis().name(), !off.contains(c.getId())))
                .toList();
    }

    /** Replace the tenant's exclusions. Each id must be a charge of the tenant's property. */
    @Transactional
    public List<TenantChargeResponse> set(UUID membershipId, Collection<UUID> excludedChargeIds) {
        TenantPropertyMembership m = require(membershipId);
        Set<UUID> wanted = validate(m.getPropertyId(), excludedChargeIds);
        exclusions.deleteByMembershipId(membershipId);
        exclusions.flush();
        for (UUID id : wanted) {
            exclusions.save(MembershipChargeExclusion.builder()
                    .membershipId(membershipId).chargeTemplateId(id).build());
        }
        log.info("Tenant charges set — membership: {}, excluded: {}", membershipId, wanted.size());
        return list(membershipId);
    }

    /**
     * Checks that every id is a charge of the property (removed charges are
     * allowed, so an exclusion can be kept). Returns them without repeats.
     */
    @Transactional(readOnly = true)
    public Set<UUID> validate(UUID propertyId, Collection<UUID> excludedChargeIds) {
        Set<UUID> wanted = new LinkedHashSet<>(excludedChargeIds == null ? List.of() : excludedChargeIds);
        for (UUID id : wanted) {
            ChargeTemplate c = charges.findById(id).orElseThrow(() -> ApiException.badRequest(
                    "CHARGE_NOT_FOUND", "A chosen charge does not exist."));
            if (!c.getPropertyId().equals(propertyId)) {
                throw ApiException.badRequest("CHARGE_OTHER_PROPERTY", "A chosen charge belongs to a different property.");
            }
        }
        return wanted;
    }

    /** Add Tenant: store the charges the new tenant does not pay (already validated). */
    @Transactional
    public void excludeForNewTenant(UUID membershipId, Collection<UUID> excludedChargeIds) {
        for (UUID id : new LinkedHashSet<>(excludedChargeIds)) {
            exclusions.save(MembershipChargeExclusion.builder()
                    .membershipId(membershipId).chargeTemplateId(id).build());
        }
    }

    /** Billing: membershipId → charges that tenant does not pay. */
    @Transactional(readOnly = true)
    public Map<UUID, Set<UUID>> exclusionsFor(Collection<UUID> membershipIds) {
        Map<UUID, Set<UUID>> out = new HashMap<>();
        if (membershipIds.isEmpty()) {
            return out;
        }
        for (MembershipChargeExclusion e : exclusions.findByMembershipIdIn(membershipIds)) {
            out.computeIfAbsent(e.getMembershipId(), k -> new HashSet<>()).add(e.getChargeTemplateId());
        }
        return out;
    }

    private Set<UUID> excludedIds(UUID membershipId) {
        Set<UUID> s = new HashSet<>();
        for (MembershipChargeExclusion e : exclusions.findByMembershipId(membershipId)) {
            s.add(e.getChargeTemplateId());
        }
        return s;
    }

    private TenantPropertyMembership require(UUID membershipId) {
        return memberships.findById(membershipId).orElseThrow(() -> ApiException.notFound(
                "MEMBERSHIP_NOT_FOUND", "Tenancy not found."));
    }
}
