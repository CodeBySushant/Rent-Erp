package com.renterp.domain.billing.service;

import com.renterp.common.exception.InvalidOperationException;
import com.renterp.domain.billing.entity.TenantBillAdjustment;
import com.renterp.domain.billing.repository.TenantBillAdjustmentRepository;
import com.renterp.domain.property.repository.PropertyRepository;
import com.renterp.domain.tenancy.repository.TenantPropertyMembershipRepository;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Batch 40: one-off charges not yet on a bill can be removed. */
class OneOffChargeCycleTest {

    private final TenantBillAdjustmentRepository repo = mock(TenantBillAdjustmentRepository.class);
    private final BillAdjustmentService service = new BillAdjustmentService(repo,
            mock(TenantPropertyMembershipRepository.class), mock(PropertyRepository.class));

    private TenantBillAdjustment adj(TenantBillAdjustment.Source source, TenantBillAdjustment.Status status) {
        TenantBillAdjustment a = TenantBillAdjustment.builder().membershipId(UUID.randomUUID())
                .propertyId(UUID.randomUUID()).adjustmentType(TenantBillAdjustment.AdjustmentType.CHARGE)
                .source(source).amount(new BigDecimal("500")).status(status).build();
        a.setId(UUID.randomUUID());
        when(repo.findById(a.getId())).thenReturn(Optional.of(a));
        when(repo.save(any())).thenAnswer(i -> i.getArgument(0));
        return a;
    }

    @Test
    void aPendingOneOffChargeIsRemoved() {
        TenantBillAdjustment a = adj(TenantBillAdjustment.Source.ONE_TIME, TenantBillAdjustment.Status.PENDING);
        assertThat(service.cancel(a.getId()).getStatus()).isEqualTo("VOID");
    }

    @Test
    void oneOnABillOrFromAnotherFlowStays() {
        TenantBillAdjustment applied = adj(TenantBillAdjustment.Source.ONE_TIME, TenantBillAdjustment.Status.APPLIED);
        assertThatThrownBy(() -> service.cancel(applied.getId())).isInstanceOf(InvalidOperationException.class);
        TenantBillAdjustment penalty = adj(TenantBillAdjustment.Source.PENALTY, TenantBillAdjustment.Status.PENDING);
        assertThatThrownBy(() -> service.cancel(penalty.getId())).isInstanceOf(InvalidOperationException.class);
    }
}
