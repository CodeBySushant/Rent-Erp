package com.renterp.domain.payment.service;

import com.renterp.common.exception.ApiException;
import com.renterp.domain.auth.entity.User.UserRole;
import com.renterp.domain.auth.security.AccessGuard;
import com.renterp.domain.auth.security.AuthUser;
import com.renterp.domain.billing.entity.TenantBill;
import com.renterp.domain.billing.repository.BillCarryForwardRepository;
import com.renterp.domain.billing.repository.TenantBillRepository;
import com.renterp.domain.billing.service.CarryForwardService;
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
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/** Batch 32: payments and carried-forward bills. */
class PaymentCarryForwardTest {

    private final PaymentRepository payments = mock(PaymentRepository.class);
    private final TenantBillRepository bills = mock(TenantBillRepository.class);
    private final StoredFileRepository files = mock(StoredFileRepository.class);
    private final TenantProfileRepository profiles = mock(TenantProfileRepository.class);
    private final TenantPropertyMembershipRepository memberships = mock(TenantPropertyMembershipRepository.class);
    private final AccessGuard guard = mock(AccessGuard.class);
    private final NotificationService notifier = mock(NotificationService.class);
    private final FileService fileService = mock(FileService.class);
    private final CarryForwardService carryForward =
            new CarryForwardService(bills, mock(BillCarryForwardRepository.class));
    private final PaymentService service = new PaymentService(payments, bills, files, profiles, memberships,
            guard, notifier, fileService, carryForward);

    private final UUID user = UUID.randomUUID();
    private final UUID proofId = UUID.randomUUID();
    private TenantBill kartik;    // part paid, then carried to Mangsir
    private TenantBill mangsir;   // holds Kartik's 3,425

    static BigDecimal rs(String v) {
        return new BigDecimal(v).setScale(2);
    }

    TenantBill bill(String month, String total, String paid) {
        TenantBill b = TenantBill.builder().propertyId(UUID.randomUUID()).membershipId(UUID.randomUUID())
                .billingMonthBs(month).totalDue(rs(total)).amountPaid(rs(paid))
                .balanceDue(rs(total).subtract(rs(paid))).status(TenantBill.Status.ISSUED)
                .paymentStatus(TenantBill.PaymentStatus.PARTIAL).lineItems(new ArrayList<>()).build();
        b.setId(UUID.randomUUID());
        when(bills.findByIdForUpdate(b.getId())).thenReturn(Optional.of(b));
        when(bills.findById(b.getId())).thenReturn(Optional.of(b));
        return b;
    }

    @BeforeEach
    void setUp() {
        when(guard.requireUser()).thenReturn(new AuthUser(user, UUID.randomUUID(), UserRole.TENANT));
        kartik = bill("2083-07", "10000", "6575");
        mangsir = bill("2083-08", "13425", "0");
        mangsir.setCarriedInAmount(rs("3425"));
        kartik.setCarriedToBillId(mangsir.getId());
        kartik.setCarriedOutAmount(rs("3425"));
        kartik.setBalanceDue(rs("0"));
        kartik.setPaymentStatus(TenantBill.PaymentStatus.CARRIED_FORWARD);

        StoredFile proof = StoredFile.builder().id(proofId).ownerUserId(user)
                .purpose(FilePurpose.PAYMENT_PROOF).contentType("image/jpeg").originalName("r.jpg").build();
        when(files.findByIdAndDeletedAtIsNull(proofId)).thenReturn(Optional.of(proof));
        when(fileService.attachToProperty(any(), any())).thenAnswer(i -> i.getArgument(0));
        when(payments.save(any(Payment.class))).thenAnswer(i -> {
            Payment p = i.getArgument(0);
            if (p.getId() == null) p.setId(UUID.randomUUID());
            return p;
        });
        when(memberships.findById(any())).thenReturn(Optional.empty());
        when(payments.findFirstByBillIdAndSourceAndStatusOrderByCreatedAtDesc(any(), any(), any()))
                .thenReturn(Optional.empty());
    }

    RecordPaymentRequest request(String amount) {
        RecordPaymentRequest r = new RecordPaymentRequest();
        r.setAmount(new BigDecimal(amount));
        r.setMethod(Payment.Method.CASH);
        r.setPaidAtBs("2083-08-10");
        r.setProofFileId(proofId);
        return r;
    }

    @Test
    void aCarriedBillTakesNoNewPayment() {
        assertThatThrownBy(() -> service.record(kartik.getId(), request("1000"), null))
                .isInstanceOf(ApiException.class)
                .hasMessageContaining("2083-08");
        assertThatThrownBy(() -> service.submitProof(kartik.getId(), request("1000"), null))
                .isInstanceOf(ApiException.class)
                .hasMessageContaining("Pay that bill instead");
        verify(payments, never()).save(any());
        assertThat(mangsir.getAmountPaid()).isEqualByComparingTo("0");
    }

    @Test
    void thePaymentOnTheNewBillPaysTheConsolidatedTotal() {
        PaymentResponse r = service.record(mangsir.getId(), request("13425"), null);

        assertThat(r.bill().balanceDue()).isEqualByComparingTo("0");
        assertThat(mangsir.getPaymentStatus()).isEqualTo(TenantBill.PaymentStatus.PAID);
        // The old bill and its history are untouched.
        assertThat(kartik.getAmountPaid()).isEqualByComparingTo("6575");
        assertThat(kartik.getPaymentStatus()).isEqualTo(TenantBill.PaymentStatus.CARRIED_FORWARD);
    }

    @Test
    void aPartPaymentPaysTheCarriedMoneyFirst() {
        service.record(mangsir.getId(), request("5000"), null);

        assertThat(mangsir.getBalanceDue()).isEqualByComparingTo("8425");
        assertThat(mangsir.carriedInUnpaid()).isEqualByComparingTo("0");
        assertThat(mangsir.ownUnpaid()).isEqualByComparingTo("8425");
    }

    @Test
    void aReceiptSentBeforeTheCarryIsAppliedToTheBillHoldingTheMoney() {
        Payment waiting = Payment.builder().id(UUID.randomUUID()).billId(kartik.getId())
                .propertyId(kartik.getPropertyId()).membershipId(kartik.getMembershipId())
                .amount(rs("3425")).method(Payment.Method.WALLET).source(Source.TENANT_PROOF)
                .status(Status.PENDING).paidAtBs("2083-07-20").build();
        when(payments.findByIdForUpdate(waiting.getId())).thenReturn(Optional.of(waiting));

        PaymentResponse r = service.approve(waiting.getId());

        assertThat(waiting.getStatus()).isEqualTo(Status.APPROVED);
        assertThat(waiting.getBillId()).isEqualTo(kartik.getId());          // sent for Kartik
        assertThat(waiting.getAppliedBillId()).isEqualTo(mangsir.getId());  // money went to Mangsir
        assertThat(mangsir.getAmountPaid()).isEqualByComparingTo("3425");
        assertThat(mangsir.getBalanceDue()).isEqualByComparingTo("10000");
        assertThat(kartik.getAmountPaid()).isEqualByComparingTo("6575");     // counted once, on Mangsir
        assertThat(r.appliedBillId()).isEqualTo(mangsir.getId());
        assertThat(r.appliedMonthBs()).isEqualTo("2083-08");
    }

    @Test
    void aSecondReceiptIsRefusedWhileOneWaitsOnTheCarriedBill() {
        when(payments.existsWaitingFor(mangsir.getId(), Status.PENDING)).thenReturn(true);

        assertThatThrownBy(() -> service.submitProof(mangsir.getId(), request("13425"), null))
                .isInstanceOf(ApiException.class)
                .hasMessageContaining("already waiting");
    }

    @Test
    void noPaymentCanExceedTheConsolidatedBalance() {
        assertThatThrownBy(() -> service.record(mangsir.getId(), request("13426"), null))
                .isInstanceOf(ApiException.class);
        assertThat(mangsir.getAmountPaid()).isEqualByComparingTo("0");
    }
}
