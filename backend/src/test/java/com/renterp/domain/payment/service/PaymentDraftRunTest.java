package com.renterp.domain.payment.service;

import com.renterp.common.exception.ApiException;
import com.renterp.domain.auth.security.AccessGuard;
import com.renterp.domain.billing.entity.BillingRun;
import com.renterp.domain.billing.entity.TenantBill;
import com.renterp.domain.billing.repository.BillingRunRepository;
import com.renterp.domain.billing.repository.TenantBillRepository;
import com.renterp.domain.billing.service.CarryForwardService;
import com.renterp.domain.file.repository.StoredFileRepository;
import com.renterp.domain.file.service.FileService;
import com.renterp.domain.notification.service.NotificationService;
import com.renterp.domain.payment.repository.PaymentRepository;
import com.renterp.domain.tenancy.repository.TenantProfileRepository;
import com.renterp.domain.tenancy.repository.TenantPropertyMembershipRepository;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Batch 40 (M05): no payment is applied while a later bill run waits as a draft. */
class PaymentDraftRunTest {

    private final BillingRunRepository runs = mock(BillingRunRepository.class);
    private final PaymentService service = new PaymentService(mock(PaymentRepository.class),
            mock(TenantBillRepository.class), mock(StoredFileRepository.class), mock(TenantProfileRepository.class),
            mock(TenantPropertyMembershipRepository.class), mock(AccessGuard.class), mock(NotificationService.class),
            mock(FileService.class), mock(CarryForwardService.class));
    private final UUID propertyId = UUID.randomUUID();

    private TenantBill bill(String month) {
        return TenantBill.builder().propertyId(propertyId).billingMonthBs(month).build();
    }

    private void drafts(String... months) {
        List<BillingRun> list = new java.util.ArrayList<>();
        for (String m : months) {
            list.add(BillingRun.builder().propertyId(propertyId).billingMonthBs(m).build());
        }
        when(runs.findByPropertyIdAndStatus(propertyId, BillingRun.Status.DRAFT)).thenReturn(list);
    }

    @Test
    void aLaterDraftHoldsThePayment() {
        service.setRuns(runs);
        drafts("2083-08");
        assertThatThrownBy(() -> service.requireNoDraftAfter(bill("2083-07")))
                .isInstanceOf(ApiException.class).hasMessageContaining("2083-08");
    }

    @Test
    void theDraftOfTheSameMonthOrNoneDoesNot() {
        service.setRuns(runs);
        drafts("2083-07");
        assertThatCode(() -> service.requireNoDraftAfter(bill("2083-07"))).doesNotThrowAnyException();
        drafts();
        assertThatCode(() -> service.requireNoDraftAfter(bill("2083-07"))).doesNotThrowAnyException();
    }
}
