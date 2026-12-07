package com.renterp.domain.payment.service;

import com.renterp.common.exception.ApiException;
import com.renterp.domain.auth.security.AccessGuard;
import com.renterp.domain.auth.security.AuthUser;
import com.renterp.domain.billing.entity.TenantBill;
import com.renterp.domain.billing.repository.TenantBillRepository;
import com.renterp.domain.file.entity.StoredFile;
import com.renterp.domain.file.entity.StoredFile.FilePurpose;
import com.renterp.domain.file.repository.StoredFileRepository;
import com.renterp.domain.file.service.FileService;
import com.renterp.domain.notification.service.NotificationService;
import com.renterp.domain.payment.dto.PaymentResponse;
import com.renterp.domain.payment.dto.RecordPaymentRequest;
import com.renterp.domain.payment.entity.Payment;
import com.renterp.domain.payment.entity.Payment.Source;
import com.renterp.domain.payment.entity.Payment.Status;
import com.renterp.domain.payment.repository.PaymentRepository;
import com.renterp.domain.tenancy.repository.TenantProfileRepository;
import com.renterp.domain.tenancy.repository.TenantPropertyMembershipRepository;
import com.renterp.domain.auth.entity.User.UserRole;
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
import static org.mockito.Mockito.*;

/** Batch 31: a receipt sent again after a rejection replaces the rejected one. */
class PaymentResubmissionTest {

    private final PaymentRepository payments = mock(PaymentRepository.class);
    private final TenantBillRepository bills = mock(TenantBillRepository.class);
    private final StoredFileRepository files = mock(StoredFileRepository.class);
    private final TenantProfileRepository profiles = mock(TenantProfileRepository.class);
    private final TenantPropertyMembershipRepository memberships = mock(TenantPropertyMembershipRepository.class);
    private final AccessGuard guard = mock(AccessGuard.class);
    private final NotificationService notifier = mock(NotificationService.class);
    private final FileService fileService = mock(FileService.class);
    private final com.renterp.domain.billing.service.CarryForwardService carryForward =
            new com.renterp.domain.billing.service.CarryForwardService(bills,
                    mock(com.renterp.domain.billing.repository.BillCarryForwardRepository.class));
    private final PaymentService service = new PaymentService(payments, bills, files, profiles, memberships,
            guard, notifier, fileService, carryForward);

    private final UUID tenantUser = UUID.randomUUID();
    private final UUID billId = UUID.randomUUID();
    private final UUID proofId = UUID.randomUUID();
    private TenantBill bill;

    @BeforeEach
    void setUp() {
        when(guard.requireUser()).thenReturn(new AuthUser(tenantUser, UUID.randomUUID(), UserRole.TENANT));
        bill = TenantBill.builder().propertyId(UUID.randomUUID()).membershipId(UUID.randomUUID())
                .billingMonthBs("2083-07").balanceDue(new BigDecimal("5310")).status(TenantBill.Status.ISSUED)
                .build();
        bill.setId(billId);
        when(bills.findByIdForUpdate(billId)).thenReturn(Optional.of(bill));
        when(bills.findById(billId)).thenReturn(Optional.of(bill));
        StoredFile proof = StoredFile.builder().id(proofId).ownerUserId(tenantUser)
                .purpose(FilePurpose.PAYMENT_PROOF).contentType("image/jpeg").originalName("receipt.jpg").build();
        when(files.findByIdAndDeletedAtIsNull(proofId)).thenReturn(Optional.of(proof));
        when(files.findById(proofId)).thenReturn(Optional.of(proof));
        when(fileService.attachToProperty(any(), any())).thenAnswer(i -> i.getArgument(0));
        when(payments.save(any(Payment.class))).thenAnswer(i -> {
            Payment p = i.getArgument(0);
            if (p.getId() == null) p.setId(UUID.randomUUID());
            return p;
        });
        when(memberships.findById(any())).thenReturn(Optional.empty());
    }

    private RecordPaymentRequest proof() {
        RecordPaymentRequest r = new RecordPaymentRequest();
        r.setAmount(new BigDecimal("5310"));
        r.setMethod(Payment.Method.WALLET);
        r.setPaidAtBs("2083-08-20");
        r.setReference("637289292");
        r.setProofFileId(proofId);
        return r;
    }

    private Payment rejected() {
        return Payment.builder().id(UUID.randomUUID()).billId(billId).source(Source.TENANT_PROOF)
                .status(Status.REJECTED).rejectionReason("Receipt is blurry").amount(new BigDecimal("5310"))
                .method(Payment.Method.WALLET).paidAtBs("2083-08-20").build();
    }

    @Test
    void aReceiptSentAgainReplacesTheRejectedOne() {
        Payment old = rejected();
        when(payments.findFirstByBillIdAndSourceAndStatusOrderByCreatedAtDesc(billId, Source.TENANT_PROOF, Status.REJECTED))
                .thenReturn(Optional.of(old));
        when(payments.findFirstByReplacesPaymentId(old.getId())).thenReturn(Optional.empty());
        when(payments.findById(old.getId())).thenReturn(Optional.of(old));

        PaymentResponse r = service.submitProof(billId, proof(), null);

        assertThat(r.status()).isEqualTo("PENDING");
        assertThat(r.replacesPaymentId()).isEqualTo(old.getId());
        assertThat(r.previousRejectionReason()).isEqualTo("Receipt is blurry");
        assertThat(r.proofContentType()).isEqualTo("image/jpeg");
        assertThat(r.billingMonthBs()).isEqualTo("2083-07");
        ArgumentCaptor<String> body = ArgumentCaptor.forClass(String.class);
        verify(notifier).toPropertyStaff(any(), any(), body.capture(), any(), any());
        assertThat(body.getValue()).contains("sent again");
    }

    @Test
    void aFirstReceiptReplacesNothing() {
        when(payments.findFirstByBillIdAndSourceAndStatusOrderByCreatedAtDesc(any(), any(), any()))
                .thenReturn(Optional.empty());
        PaymentResponse r = service.submitProof(billId, proof(), null);
        assertThat(r.replacesPaymentId()).isNull();
    }

    @Test
    void aRejectedReceiptIsReplacedOnlyOnce() {
        Payment old = rejected();
        when(payments.findFirstByBillIdAndSourceAndStatusOrderByCreatedAtDesc(any(), any(), any()))
                .thenReturn(Optional.of(old));
        when(payments.findFirstByReplacesPaymentId(old.getId()))
                .thenReturn(Optional.of(Payment.builder().id(UUID.randomUUID()).build()));
        PaymentResponse r = service.submitProof(billId, proof(), null);
        assertThat(r.replacesPaymentId()).isNull();
    }

    @Test
    void aSecondWaitingReceiptIsRefused() {
        when(payments.existsWaitingFor(billId, Status.PENDING)).thenReturn(true);
        assertThatThrownBy(() -> service.submitProof(billId, proof(), null))
                .isInstanceOf(ApiException.class)
                .hasMessageContaining("already waiting");
        verify(payments, never()).save(any());
    }

    @Test
    void theRejectedReceiptShowsWhatReplacedIt() {
        Payment old = rejected();
        Payment again = Payment.builder().id(UUID.randomUUID()).billId(billId).source(Source.TENANT_PROOF)
                .status(Status.PENDING).replacesPaymentId(old.getId()).amount(new BigDecimal("5310"))
                .method(Payment.Method.WALLET).paidAtBs("2083-08-21").build();
        when(payments.findForBill(billId)).thenReturn(List.of(again, old));
        when(payments.findFirstByReplacesPaymentId(old.getId())).thenReturn(Optional.of(again));
        when(payments.findById(old.getId())).thenReturn(Optional.of(old));

        List<PaymentResponse> list = service.forBill(billId);

        assertThat(list.get(0).replacesPaymentId()).isEqualTo(old.getId());
        assertThat(list.get(1).replacedByPaymentId()).isEqualTo(again.getId());
    }
}
