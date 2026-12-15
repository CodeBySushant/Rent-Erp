package com.renterp.domain.property.service;

import com.renterp.common.exception.ApiException;
import com.renterp.domain.billing.entity.BillingRun;
import com.renterp.domain.billing.repository.BillingRunRepository;
import com.renterp.domain.tenancy.repository.TenantPropertyMembershipRepository;
import jakarta.persistence.EntityManager;
import com.renterp.common.exception.InvalidOperationException;
import com.renterp.common.exception.ResourceNotFoundException;
import com.renterp.domain.property.dto.CreatePropertyRequest;
import com.renterp.domain.property.dto.PropertyResponse;
import com.renterp.domain.property.dto.UpdatePropertyRequest;
import com.renterp.domain.auth.repository.UserRepository;
import com.renterp.domain.auth.security.AccessGuard;
import com.renterp.domain.auth.security.AuthUser;
import com.renterp.domain.propertyaccess.entity.PropertyAccess.AccessRole;
import com.renterp.domain.meter.repository.MeterRepository;
import com.renterp.domain.property.entity.Property;
import com.renterp.domain.property.entity.Property.ElectricityBillingMode;
import com.renterp.domain.property.repository.PropertyRepository;
import com.renterp.domain.propertyaccess.service.PropertyAccessService;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Service
public class PropertyService {

    private static final Logger log = LogManager.getLogger(PropertyService.class);

    private final PropertyRepository propertyRepository;
    private final UserRepository userRepository;
    private final PropertyAccessService propertyAccessService;
    private final MeterRepository meterRepository;
    private final AccessGuard accessGuard;
    private final JoinCodeGenerator joinCodeGenerator;
    private final BillingRunRepository billingRunRepository;
    private final TenantPropertyMembershipRepository membershipRepository;
    private final EntityManager em;

    public PropertyService(PropertyRepository propertyRepository, UserRepository userRepository,
                            PropertyAccessService propertyAccessService,
                            MeterRepository meterRepository, AccessGuard accessGuard,
                            JoinCodeGenerator joinCodeGenerator, BillingRunRepository billingRunRepository,
                            TenantPropertyMembershipRepository membershipRepository, EntityManager em) {
        this.billingRunRepository = billingRunRepository;
        this.membershipRepository = membershipRepository;
        this.em = em;
        this.joinCodeGenerator = joinCodeGenerator;
        this.propertyRepository = propertyRepository;
        this.userRepository = userRepository;
        this.propertyAccessService = propertyAccessService;
        this.meterRepository = meterRepository;
        this.accessGuard = accessGuard;
    }

    // ── Create ─────────────────────────────────────────────────────────────────

    @Transactional
    public PropertyResponse createProperty(CreatePropertyRequest request) {
        // The owner is the caller. Only an admin may create a property for
        // someone else; a non-admin's ownerUserId in the body is ignored. A
        // request with no caller (AUTH_ENFORCED=false, dev only) must name one.
        Optional<AuthUser> caller = accessGuard.current();
        UUID ownerUserId;
        if (caller.isPresent() && !caller.get().isAdmin()) {
            ownerUserId = caller.get().userId();
        } else if (request.getOwnerUserId() != null) {
            ownerUserId = request.getOwnerUserId();
        } else if (caller.isPresent()) {
            ownerUserId = caller.get().userId();
        } else {
            accessGuard.requireUser();
            throw ApiException.badRequest("OWNER_REQUIRED", "ownerUserId is required");
        }
        log.debug("Creating property — owner: {}, name: {}", ownerUserId, request.getName());

        // Checked explicitly rather than left to the DB FK constraint — without this,
        // a bad ownerUserId falls through to GlobalExceptionHandler's generic 500
        // catch-all instead of a clean 404.
        if (!userRepository.existsById(ownerUserId)) {
            log.warn("Property creation failed — owner user not found: {}", ownerUserId);
            throw new ResourceNotFoundException("User", "id", ownerUserId);
        }

        Property property = Property.builder()
                .joinCode(joinCodeGenerator.newCode(request.getName(), request.getCity()))
                .ownerUserId(ownerUserId)
                .name(request.getName())
                .address(request.getAddress())
                .city(request.getCity())
                .electricityBillingMode(request.getElectricityBillingMode())
                .waterMode(request.getWaterMode())
                .defaultSplitRule(request.getDefaultSplitRule())
                .neaTariffMode(request.getNeaTariffMode())
                .midMonthDepartureRateMode(request.getMidMonthDepartureRateMode())
                .billingDay(request.getBillingDay())
                .billingCalendar(request.getBillingCalendar() == null
                        ? com.renterp.domain.property.entity.Property.BillingCalendar.BS : request.getBillingCalendar())
                .gracePeriodDays(request.getGracePeriodDays())
                .paymentModelDefault(request.getPaymentModelDefault())
                .vacancyNoticePeriodDays(request.getVacancyNoticePeriodDays())
                .moveOutDayChargeable(request.isMoveOutDayChargeable())
                .commonUnitsChargedToTenants(request.isCommonUnitsChargedToTenants())
                .penaltyType(request.getPenaltyType())
                .penaltyFrequency(request.getPenaltyFrequency())
                .penaltyGraceDays(request.getPenaltyGraceDays())
                .penaltyCapAmount(positiveOrNull(request.getPenaltyCapAmount()))
                .penaltyAmount(request.getPenaltyAmount())
                .moveOutChargeAmount(positiveOrNull(request.getMoveOutChargeAmount()))
                .lateDepartureChargeType(request.getLateDepartureChargeType())
                .lateDepartureChargeAmount(request.getLateDepartureChargeAmount())
                .roundingMethod(request.getRoundingMethod())
                .roundingRemainderTo(request.getRoundingRemainderTo())
                .overageThresholdPercent(request.getOverageThresholdPercent())
                .overageAction(request.getOverageAction())
                .tdsEnabled(request.isTdsEnabled())
                .tdsRatePercent(request.getTdsRatePercent())
                .disputeWindowDays(request.getDisputeWindowDays())
                .build();

        Property saved = propertyRepository.save(property);
        log.info("Property created successfully — id: {}, owner: {}, name: {}", saved.getId(), saved.getOwnerUserId(), saved.getName());

        // Every property gets an OWNER row in property_access alongside owner_user_id, so
        // permission checks have one source of truth (spec §4.2/§20.1) — see PropertyAccessService.
        propertyAccessService.createOwnerGrant(saved.getId(), saved.getOwnerUserId());

        return PropertyResponse.from(saved);
    }

    // ── Read single ────────────────────────────────────────────────────────────

    @Transactional(readOnly = true)
    public PropertyResponse getPropertyById(UUID id) {
        log.debug("Fetching property by id: {}", id);
        accessGuard.requirePropertyAccess(id, AccessRole.VIEW_ONLY);

        Property property = propertyRepository.findById(id)
                .orElseThrow(() -> {
                    log.warn("Property not found — id: {}", id);
                    return new ResourceNotFoundException("Property", "id", id);
                });

        log.debug("Property fetched — id: {}, name: {}", property.getId(), property.getName());
        return PropertyResponse.from(property);
    }

    // ── Read all (paginated, optionally filtered by owner) ────────────────────

    @Transactional(readOnly = true)
    public Page<PropertyResponse> getAllProperties(UUID ownerUserId, Pageable pageable) {
        log.debug("Fetching properties — owner: {}, page: {}, size: {}", ownerUserId, pageable.getPageNumber(), pageable.getPageSize());

        // A logged-in owner, manager or viewer sees the properties they hold a
        // grant on - the ownerUserId filter is only honoured for an admin (or a
        // dev request with no token).
        Optional<List<UUID>> visible = accessGuard.visiblePropertyIds();
        Page<Property> page;
        if (visible.isPresent()) {
            page = visible.get().isEmpty()
                    ? Page.empty(pageable)
                    : propertyRepository.findByIdInAndActiveTrue(visible.get(), pageable);
        } else {
            page = (ownerUserId != null)
                    ? propertyRepository.findByOwnerUserId(ownerUserId, pageable)
                    : propertyRepository.findAll(pageable);
        }

        Page<PropertyResponse> response = page.map(PropertyResponse::from);
        log.debug("Properties fetched — total: {}, page: {}/{}", response.getTotalElements(), response.getNumber() + 1, response.getTotalPages());
        return response;
    }

    // ── Update ─────────────────────────────────────────────────────────────────

    @Transactional
    public PropertyResponse updateProperty(UUID id, UpdatePropertyRequest request) {
        log.debug("Updating property — id: {}", id);
        accessGuard.requirePropertyAccess(id, AccessRole.MANAGER);

        Property property = propertyRepository.findById(id)
                .orElseThrow(() -> {
                    log.warn("Update failed — property not found — id: {}", id);
                    return new ResourceNotFoundException("Property", "id", id);
                });
        if (!property.isActive()) {   // M8
            throw ApiException.conflict("PROPERTY_INACTIVE", "This property has been closed. Changes are no longer possible.");
        }
        // M10: billing settings are frozen while a bill run is still a draft -
        // the draft was computed with the old settings and confirming it would
        // send bills that no longer match the property. Send or discard it first.
        if (changesBillingSettings(request)
                && billingRunRepository.existsByPropertyIdAndStatus(id, BillingRun.Status.DRAFT)) {
            throw ApiException.conflict("DRAFT_RUN_OPEN",
                    "Send or discard this month's draft bills before changing billing settings.");
        }

        if (request.getName() != null) {
            property.setName(request.getName());
        }
        if (request.getAddress() != null) {
            property.setAddress(request.getAddress());
        }
        if (request.getCity() != null) {
            property.setCity(request.getCity());
        }
        if (request.getElectricityBillingMode() != null
                && request.getElectricityBillingMode() != property.getElectricityBillingMode()) {
            // Spec §6.5 gate — switching TO a metered mode requires at least one active meter to
            // already exist for this property. Without it, the property would enter a metered
            // billing mode with nothing to read against and the first billing run would silently
            // no-op. The reciprocal switch (metered → non-metered) is deliberately not gated;
            // meters just become inert. Opening-reading enforcement (the second half of §6.5)
            // waits on MeterReadingController.
            ElectricityBillingMode next = request.getElectricityBillingMode();
            boolean switchingToMetered =
                    (next == ElectricityBillingMode.SUB_METERED || next == ElectricityBillingMode.MAIN_METER_ONLY);
            if (switchingToMetered && !meterRepository.existsByPropertyIdAndActive(property.getId(), true)) {
                throw new InvalidOperationException(
                        "Cannot switch electricity billing mode to " + next + " — no active meter exists for this property (spec §6.5)");
            }
            property.setElectricityBillingMode(next);
        }
        if (request.getWaterMode() != null) {
            property.setWaterMode(request.getWaterMode());
        }
        if (request.getDefaultSplitRule() != null) {
            property.setDefaultSplitRule(request.getDefaultSplitRule());
        }
        if (request.getNeaTariffMode() != null) {
            property.setNeaTariffMode(request.getNeaTariffMode());
        }
        if (request.getMidMonthDepartureRateMode() != null) {
            property.setMidMonthDepartureRateMode(request.getMidMonthDepartureRateMode());
        }
        if (request.getBillingDay() != null) {
            property.setBillingDay(request.getBillingDay());
        }
        if (request.getGracePeriodDays() != null) {
            property.setGracePeriodDays(request.getGracePeriodDays());
        }
        if (request.getPaymentModelDefault() != null) {
            property.setPaymentModelDefault(request.getPaymentModelDefault());
        }
        if (request.getVacancyNoticePeriodDays() != null) {
            property.setVacancyNoticePeriodDays(request.getVacancyNoticePeriodDays());
        }
        if (request.getMoveOutDayChargeable() != null) {
            property.setMoveOutDayChargeable(request.getMoveOutDayChargeable());
        }
        if (request.getCommonUnitsChargedToTenants() != null) {
            property.setCommonUnitsChargedToTenants(request.getCommonUnitsChargedToTenants());
        }
        if (request.getPenaltyType() != null) {
            property.setPenaltyType(request.getPenaltyType());
        }
        if (request.getPenaltyFrequency() != null) {
            property.setPenaltyFrequency(request.getPenaltyFrequency());
        }
        if (request.getPenaltyGraceDays() != null) {
            property.setPenaltyGraceDays(request.getPenaltyGraceDays());
        }
        applyPolicies(property, request);
        if (request.getLateDepartureChargeType() != null) {
            property.setLateDepartureChargeType(request.getLateDepartureChargeType());
        }
        if (request.getLateDepartureChargeAmount() != null) {
            property.setLateDepartureChargeAmount(request.getLateDepartureChargeAmount());
        }
        if (request.getRoundingMethod() != null) {
            property.setRoundingMethod(request.getRoundingMethod());
        }
        if (request.getRoundingRemainderTo() != null) {
            property.setRoundingRemainderTo(request.getRoundingRemainderTo());
        }
        if (request.getOverageThresholdPercent() != null) {
            property.setOverageThresholdPercent(request.getOverageThresholdPercent());
        }
        if (request.getOverageAction() != null) {
            property.setOverageAction(request.getOverageAction());
        }
        if (request.getTdsEnabled() != null) {
            property.setTdsEnabled(request.getTdsEnabled());
        }
        if (request.getTdsRatePercent() != null) {
            property.setTdsRatePercent(request.getTdsRatePercent());
        }
        if (request.getDisputeWindowDays() != null) {
            property.setDisputeWindowDays(request.getDisputeWindowDays());
        }
        if (request.getMoveDayTaskDays() != null) {
            property.setMoveDayTaskDays(request.getMoveDayTaskDays());
        }
        if (request.getCycleOpenDays() != null) {
            property.setCycleOpenDays(request.getCycleOpenDays() == 0 ? null : request.getCycleOpenDays());
        }

        // saveAndFlush so JPA auditing's @LastModifiedDate lands on the managed entity
        // before the response DTO is built — see UserService.updateUser for why.
        Property updated = propertyRepository.saveAndFlush(property);
        log.info("Property updated successfully — id: {}", updated.getId());

        return PropertyResponse.from(updated);
    }

    // ── Soft Delete ────────────────────────────────────────────────────────────

    @Transactional
    public void deleteProperty(UUID id) {
        log.debug("Soft deleting property — id: {}", id);
        accessGuard.requirePropertyAccess(id, AccessRole.OWNER);

        Property property = propertyRepository.findById(id)
                .orElseThrow(() -> {
                    log.warn("Delete failed — property not found — id: {}", id);
                    return new ResourceNotFoundException("Property", "id", id);
                });

        if (!property.isActive()) {
            log.warn("Delete skipped — property already inactive — id: {}", id);
            return;
        }
        // M8: a property with people living in it, or bills still in draft,
        // cannot be closed.
        if (!membershipRepository.findByPropertyIdAndStatus(id,
                com.renterp.domain.tenancy.entity.TenantPropertyMembership.MembershipStatus.ACTIVE).isEmpty()) {
            throw ApiException.conflict("PROPERTY_HAS_TENANTS",
                    "Tenants still live here. Move them out before closing the property.");
        }
        if (billingRunRepository.existsByPropertyIdAndStatus(id, BillingRun.Status.DRAFT)) {
            throw ApiException.conflict("DRAFT_RUN_OPEN", "Send or discard the draft bills before closing the property.");
        }
        // Shared access ends with the property; the owner keeps read access to
        // its history. Waiting join requests are cancelled.
        em.createQuery("update PropertyAccess a set a.active = false, a.version = a.version + 1 "
                        + "where a.propertyId = :id and a.active = true and a.role <> :owner")
                .setParameter("id", id)
                .setParameter("owner", AccessRole.OWNER)
                .executeUpdate();
        em.createQuery("update JoinRequest j set j.status = :cancelled, j.version = j.version + 1 "
                        + "where j.propertyId = :id and j.status = :pending")
                .setParameter("id", id)
                .setParameter("cancelled", com.renterp.domain.tenancy.entity.JoinRequest.JoinRequestStatus.CANCELLED)
                .setParameter("pending", com.renterp.domain.tenancy.entity.JoinRequest.JoinRequestStatus.PENDING)
                .executeUpdate();

        property.setActive(false);
        propertyRepository.saveAndFlush(property);
        log.info("Property soft deleted — id: {}", id);
    }

    /** M10: whether the update touches anything the billing engine reads. */
    private static boolean changesBillingSettings(UpdatePropertyRequest r) {
        return r.getElectricityBillingMode() != null || r.getWaterMode() != null || r.getDefaultSplitRule() != null
                || r.getNeaTariffMode() != null || r.getMidMonthDepartureRateMode() != null
                || r.getBillingDay() != null || r.getGracePeriodDays() != null || r.getPaymentModelDefault() != null
                || r.getCommonUnitsChargedToTenants() != null || r.getPenaltyType() != null
                || r.getPenaltyFrequency() != null || r.getPenaltyGraceDays() != null
                || r.getPenaltyCapAmount() != null || r.getPenaltyAmount() != null
                || r.getRoundingMethod() != null || r.getRoundingRemainderTo() != null
                || r.getOverageThresholdPercent() != null || r.getOverageAction() != null
                || r.getTdsEnabled() != null || r.getTdsRatePercent() != null;
    }

    /** Batch 42: amounts where 0 means "none". */
    static java.math.BigDecimal positiveOrNull(java.math.BigDecimal v) {
        return v == null || v.signum() <= 0 ? null : v;
    }

    /**
     * Batch 42: the Penalties and Vacancy settings. A cap of 0 means no cap;
     * turning late fees off clears their amount and cap; turning them on (or
     * changing the amount) needs an amount; a move-out charge of 0 removes it.
     */
    static void applyPolicies(Property property, UpdatePropertyRequest request) {
        // Batch 42: a cap of 0 means no cap.
        if (request.getPenaltyCapAmount() != null) {
            property.setPenaltyCapAmount(positiveOrNull(request.getPenaltyCapAmount()));
        }
        if (request.getPenaltyAmount() != null) {
            property.setPenaltyAmount(request.getPenaltyAmount());
        }
        // Batch 42: penalties on need an amount; off clears what they charged.
        if (property.getPenaltyType() == null || property.getPenaltyType() == Property.PenaltyType.NONE) {
            if (request.getPenaltyType() != null) {
                property.setPenaltyAmount(null);
                property.setPenaltyCapAmount(null);
            }
        } else if ((request.getPenaltyType() != null || request.getPenaltyAmount() != null)
                && (property.getPenaltyAmount() == null || property.getPenaltyAmount().signum() <= 0)) {
            throw new com.renterp.common.exception.InvalidOperationException("PENALTY_AMOUNT_REQUIRED",
                    "Enter the late fee amount, or turn late fees off.");
        }
        // Batch 42: the usual move-out charge; 0 removes it.
        if (request.getMoveOutChargeAmount() != null) {
            property.setMoveOutChargeAmount(positiveOrNull(request.getMoveOutChargeAmount()));
        }
    }
}
