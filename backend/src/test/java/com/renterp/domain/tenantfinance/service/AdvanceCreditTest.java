package com.renterp.domain.tenantfinance.service;

import com.renterp.common.exception.ApiException;
import com.renterp.common.util.BsCalendar;
import com.renterp.domain.auth.entity.User.UserRole;
import com.renterp.domain.auth.security.AccessGuard;
import com.renterp.domain.auth.security.AuthUser;
import com.renterp.domain.billing.entity.TenantBill;
import com.renterp.domain.billing.repository.TenantBillRepository;
import com.renterp.domain.file.repository.StoredFileRepository;
import com.renterp.domain.file.service.FileService;
import com.renterp.domain.notification.entity.Notification;
import com.renterp.domain.notification.service.NotificationService;
import com.renterp.domain.payment.entity.Payment;
import com.renterp.domain.tenancy.entity.TenantPropertyMembership;
import com.renterp.domain.tenancy.entity.TenantPropertyMembership.MembershipStatus;
import com.renterp.domain.tenancy.repository.TenantProfileRepository;
import com.renterp.domain.tenancy.repository.TenantPropertyMembershipRepository;
import com.renterp.domain.tenantfinance.dto.AdvanceCreditRequest;
import com.renterp.domain.tenantfinance.dto.AdvanceCreditResponse;
import com.renterp.domain.tenantfinance.entity.AdvanceCredit;
import com.renterp.domain.tenantfinance.entity.TenantDeposit;
import com.renterp.domain.tenantfinance.repository.AdvanceCreditRepository;
import com.renterp.domain.tenantfinance.repository.TenantDepositEntryRepository;
import com.renterp.domain.tenantfinance.repository.TenantDepositRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/** Batch 41 (CR-44, CR-15): advance credit paid outside a bill. */
class AdvanceCreditTest {

    private final AdvanceCreditRepository credits = mock(AdvanceCreditRepository.class);
    private final TenantBillRepository bills = mock(TenantBillRepository.class);
    private final TenantPropertyMembershipRepository memberships = mock(TenantPropertyMembershipRepository.class);
    private final AccessGuard guard = mock(AccessGuard.class);
    private final NotificationService notifier = mock(NotificationService.class);
    private final AdvanceCreditLedger ledger = new AdvanceCreditLedger(credits, bills);
    private final AdvanceCreditService service = new AdvanceCreditService(credits, ledger, memberships,
            mock(TenantProfileRepository.class), mock(StoredFileRepository.class), mock(FileService.class), guard,
            notifier);

    private final UUID mid = UUID.randomUUID();
    private final UUID propertyId = UUID.randomUUID();

    static BigDecimal rs(String v) {
        return new BigDecimal(v);
    }

    @BeforeEach
    void setUp() {
        when(guard.requireUser()).thenReturn(new AuthUser(UUID.randomUUID(), UUID.randomUUID(), UserRole.TENANT));
        TenantPropertyMembership m = TenantPropertyMembership.builder().id(mid).propertyId(propertyId)
                .tenantProfileId(UUID.randomUUID()).status(MembershipStatus.ACTIVE).build();
        when(memberships.findById(mid)).thenReturn(Optional.of(m));
        when(credits.saveAndFlush(any())).thenAnswer(i -> {
            AdvanceCredit c = i.getArgument(0);
            c.setId(UUID.randomUUID());
            return c;
        });
    }

    private AdvanceCreditRequest req(String amount) {
        AdvanceCreditRequest r = new AdvanceCreditRequest();
        r.setAmount(rs(amount));
        r.setMethod(Payment.Method.CASH);
        r.setPaidOnBs(BsCalendar.today());
        return r;
    }

    @Test
    void creditPaysTheDepositShortfallFirstThenTheBill() {
        AdvanceCreditLedger.Use u = AdvanceCreditLedger.use(rs("10000"), rs("3000"), rs("12000"));
        assertThat(u.toDeposit()).isEqualByComparingTo("3000");
        assertThat(u.toBill()).isEqualByComparingTo("7000");
        assertThat(u.left()).isEqualByComparingTo("0");

        AdvanceCreditLedger.Use more = AdvanceCreditLedger.use(rs("20000"), rs("0"), rs("12000"));
        assertThat(more.toBill()).isEqualByComparingTo("12000");
        assertThat(more.left()).isEqualByComparingTo("8000");

        AdvanceCreditLedger.Use small = AdvanceCreditLedger.use(rs("2000"), rs("3000"), rs("12000"));
        assertThat(small.toDeposit()).isEqualByComparingTo("2000");
        assertThat(small.toBill()).isEqualByComparingTo("0");

        AdvanceCreditLedger.Use negative = AdvanceCreditLedger.use(rs("500"), null, rs("-100"));
        assertThat(negative.toBill()).isEqualByComparingTo("0");
        assertThat(negative.left()).isEqualByComparingTo("500");
    }

    @Test
    void availableIsApprovedMinusWhatLiveBillsTook() {
        AdvanceCredit approved = AdvanceCredit.builder().membershipId(mid).amount(rs("10000"))
                .status(AdvanceCredit.Status.APPROVED).build();
        when(credits.findByMembershipIdAndStatus(mid, AdvanceCredit.Status.APPROVED)).thenReturn(List.of(approved));
        TenantBill b = TenantBill.builder().membershipId(mid).creditAppliedAmount(rs("4000"))
                .creditToDepositAmount(rs("1000")).build();
        when(bills.findByMembershipIdAndStatusNot(mid, TenantBill.Status.CANCELLED)).thenReturn(List.of(b));
        assertThat(ledger.available(mid)).isEqualByComparingTo("5000");
    }

    @Test
    void aTenantRecordWaitsForTheOwnerAndTellsThem() {
        AdvanceCreditResponse r = service.record(mid, req("5000"), true);
        assertThat(r.status()).isEqualTo("PENDING");
        assertThat(r.recordedByTenant()).isTrue();
        verify(notifier).toPropertyStaff(eq(propertyId), eq(Notification.Type.ADVANCE_CREDIT_SENT), anyString(),
                eq("ADVANCE_CREDIT"), any());
    }

    @Test
    void anOwnerRecordIsApprovedAtOnce() {
        AdvanceCreditResponse r = service.record(mid, req("5000"), false);
        assertThat(r.status()).isEqualTo("APPROVED");
        verify(notifier).toTenant(eq(mid), eq(Notification.Type.ADVANCE_CREDIT_APPROVED), anyString(),
                eq("ADVANCE_CREDIT"), any());
    }

    @Test
    void oneTenantRecordWaitsAtATimeAndNoFutureDates() {
        when(credits.existsByMembershipIdAndStatus(mid, AdvanceCredit.Status.PENDING)).thenReturn(true);
        assertThatThrownBy(() -> service.record(mid, req("5000"), true))
                .isInstanceOf(ApiException.class).hasMessageContaining("still waiting");
        AdvanceCreditRequest future = req("5000");
        future.setPaidOnBs(BsCalendar.addDays(BsCalendar.today(), 2));
        assertThatThrownBy(() -> service.record(mid, future, false))
                .isInstanceOf(ApiException.class).hasMessageContaining("future");
    }

    @Test
    void theOwnerApprovesOrRejectsOnlyAWaitingRecord() {
        UUID id = UUID.randomUUID();
        AdvanceCredit c = AdvanceCredit.builder().membershipId(mid).propertyId(propertyId).amount(rs("5000"))
                .method(Payment.Method.CASH).paidOnBs("2083-08-01").recordedByTenant(true)
                .status(AdvanceCredit.Status.PENDING).build();
        c.setId(id);
        when(credits.findByIdForUpdate(id)).thenReturn(Optional.of(c));
        assertThat(service.reject(id, " Wrong amount ").rejectReason()).isEqualTo("Wrong amount");
        assertThatThrownBy(() -> service.approve(id)).isInstanceOf(ApiException.class)
                .hasMessageContaining("already decided");
    }

    @Test
    void creditFillsTheDepositUpToTheAgreedAmountAndComesBack() {
        TenantDepositRepository deposits = mock(TenantDepositRepository.class);
        TenantDepositEntryRepository entries = mock(TenantDepositEntryRepository.class);
        DepositLedgerService dl = new DepositLedgerService(deposits, entries, memberships);
        memberships.findById(mid).get().setAgreedDepositAmount(rs("20000"));
        TenantDeposit d = TenantDeposit.builder().membershipId(mid).amount(rs("18000"))
                .status(TenantDeposit.DepositStatus.HELD).receivedAtBs("2083-01-01").build();
        when(deposits.findByMembershipId(mid)).thenReturn(Optional.of(d));
        when(deposits.saveAndFlush(any())).thenAnswer(i -> i.getArgument(0));

        assertThat(dl.shortfall(mid)).isEqualByComparingTo("2000");
        assertThat(dl.fillFromCredit(mid, rs("3000"), "2083-08-01", "From advance credit"))
                .isEqualByComparingTo("2000");
        assertThat(d.getAmount()).isEqualByComparingTo("20000");
        dl.takeBackCredit(mid, rs("2000"), "2083-08-05", "cancelled");
        assertThat(d.getAmount()).isEqualByComparingTo("18000");
    }
}
