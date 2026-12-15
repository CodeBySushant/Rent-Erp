package com.renterp.domain.billing.service;

import com.renterp.common.exception.ResourceNotFoundException;
import com.renterp.domain.billing.dto.AdjustmentResponse;
import com.renterp.domain.billing.dto.CreateAdjustmentRequest;
import com.renterp.domain.billing.entity.TenantBillAdjustment;
import com.renterp.domain.billing.repository.TenantBillAdjustmentRepository;
import com.renterp.domain.tenancy.entity.TenantPropertyMembership;
import com.renterp.domain.tenancy.repository.TenantPropertyMembershipRepository;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;

/**
 * One-time carry-forward charges/credits that follow a tenant onto their next bill, incl.
 * the vacancy bill (P9). The billing engine consumes PENDING rows at generation.
 */
@Service
public class BillAdjustmentService {

    private static final Logger log = LogManager.getLogger(BillAdjustmentService.class);

    private final TenantBillAdjustmentRepository adjustmentRepository;
    private final TenantPropertyMembershipRepository membershipRepository;
    private final com.renterp.domain.property.repository.PropertyRepository propertyRepository;

    public BillAdjustmentService(TenantBillAdjustmentRepository adjustmentRepository,
                                 TenantPropertyMembershipRepository membershipRepository,
                                 com.renterp.domain.property.repository.PropertyRepository propertyRepository) {
        this.adjustmentRepository = adjustmentRepository;
        this.membershipRepository = membershipRepository;
        this.propertyRepository = propertyRepository;
    }

    @Transactional
    public AdjustmentResponse create(UUID membershipId, CreateAdjustmentRequest req) {
        TenantPropertyMembership m = membershipRepository.findById(membershipId)
                .orElseThrow(() -> new ResourceNotFoundException("TenantPropertyMembership", "id", membershipId));
        // M11: an adjustment is carried onto the tenancy's next bill; an ended
        // tenancy has none, so it would stay PENDING forever.
        if (m.getStatus() != TenantPropertyMembership.MembershipStatus.ACTIVE) {
            throw new com.renterp.common.exception.InvalidOperationException("TENANCY_ENDED",
                    "This tenancy has ended. Add the amount to the move-out settlement instead.");
        }
        // Batch 40 (CR-53): one-off charges are added while the bill cycle is open.
        propertyRepository.findById(m.getPropertyId()).ifPresent(p -> {
            var w = com.renterp.domain.meterreading.service.ReadingDueService.cycleOf(p,
                    com.renterp.common.util.BsCalendar.today());
            if (!w.isOpen()) {
                throw new com.renterp.common.exception.InvalidOperationException("CYCLE_NOT_OPEN",
                        "One-off charges can be added from " + w.opens() + ", when the bill cycle opens.");
            }
        });
        TenantBillAdjustment a = TenantBillAdjustment.builder()
                .membershipId(membershipId)
                .propertyId(m.getPropertyId())
                .adjustmentType(req.getAdjustmentType())
                .source(TenantBillAdjustment.Source.ONE_TIME)
                .amount(req.getAmount())
                .reason(req.getReason())
                .status(TenantBillAdjustment.Status.PENDING)
                .createdBy(req.getCreatedBy())
                .build();
        TenantBillAdjustment saved = adjustmentRepository.saveAndFlush(a);
        log.info("One-time adjustment recorded — membership: {}, type: {}, amount: {}",
                membershipId, saved.getAdjustmentType(), saved.getAmount());
        return AdjustmentResponse.from(saved);
    }

    /** Batch 40: the tenancy an adjustment belongs to (for the access check). */
    @Transactional(readOnly = true)
    public UUID membershipOf(UUID adjustmentId) {
        return adjustmentRepository.findById(adjustmentId)
                .orElseThrow(() -> new ResourceNotFoundException("TenantBillAdjustment", "id", adjustmentId))
                .getMembershipId();
    }

    /** Batch 40: a one-off charge not yet on a bill can be removed (VOID). */
    @Transactional
    public AdjustmentResponse cancel(UUID adjustmentId) {
        TenantBillAdjustment a = adjustmentRepository.findById(adjustmentId)
                .orElseThrow(() -> new ResourceNotFoundException("TenantBillAdjustment", "id", adjustmentId));
        if (a.getSource() != TenantBillAdjustment.Source.ONE_TIME
                || a.getStatus() != TenantBillAdjustment.Status.PENDING) {
            throw new com.renterp.common.exception.InvalidOperationException("ADJUSTMENT_APPLIED",
                    "Only a one-off charge that is not on a bill yet can be removed.");
        }
        a.setStatus(TenantBillAdjustment.Status.VOID);
        log.info("One-time adjustment removed - id: {}", adjustmentId);
        return AdjustmentResponse.from(adjustmentRepository.save(a));
    }

    @Transactional(readOnly = true)
    public List<AdjustmentResponse> listForMembership(UUID membershipId) {
        if (!membershipRepository.existsById(membershipId)) {
            throw new ResourceNotFoundException("TenantPropertyMembership", "id", membershipId);
        }
        return adjustmentRepository.findByMembershipId(membershipId).stream()
                .map(AdjustmentResponse::from).toList();
    }
}
