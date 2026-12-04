package com.renterp.domain.tenantfinance.service;

import com.renterp.common.exception.InvalidOperationException;
import com.renterp.domain.tenancy.entity.TenantPropertyMembership;
import com.renterp.domain.tenancy.entity.TenantPropertyMembership.MembershipStatus;
import com.renterp.domain.tenancy.repository.TenantPropertyMembershipRepository;
import com.renterp.domain.tenantfinance.dto.DepositChangeRequest;
import com.renterp.domain.tenantfinance.entity.TenantDeposit;
import com.renterp.domain.tenantfinance.entity.TenantDeposit.DepositStatus;
import com.renterp.domain.tenantfinance.entity.TenantDepositEntry;
import com.renterp.domain.tenantfinance.repository.TenantDepositEntryRepository;
import com.renterp.domain.tenantfinance.repository.TenantDepositRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/** The Deposit screen: money received later, corrections, the agreed amount, history. */
class DepositLedgerServiceTest {

    private final TenantDepositRepository deposits = mock(TenantDepositRepository.class);
    private final TenantDepositEntryRepository entries = mock(TenantDepositEntryRepository.class);
    private final TenantPropertyMembershipRepository memberships = mock(TenantPropertyMembershipRepository.class);
    private final DepositLedgerService service = new DepositLedgerService(deposits, entries, memberships);

    private final UUID mid = UUID.randomUUID();
    private TenantPropertyMembership membership;

    @BeforeEach
    void setUp() {
        membership = TenantPropertyMembership.builder().id(mid).status(MembershipStatus.ACTIVE)
                .agreedDepositAmount(new BigDecimal("20000")).build();
        when(memberships.findById(mid)).thenReturn(Optional.of(membership));
        when(entries.findByMembershipIdOrderByCreatedAtDesc(mid)).thenReturn(List.of());
        when(deposits.saveAndFlush(any())).thenAnswer(i -> i.getArgument(0));
    }

    private static DepositChangeRequest req(String amount, String note) {
        DepositChangeRequest r = new DepositChangeRequest();
        r.setAmount(new BigDecimal(amount));
        r.setNote(note);
        r.setDateBs("2080-01-01");
        return r;
    }

    private TenantDeposit held(String amount) {
        TenantDeposit d = TenantDeposit.builder().membershipId(mid).amount(new BigDecimal(amount))
                .status(DepositStatus.HELD).receivedAtBs("2080-01-01").build();
        when(deposits.findByMembershipId(mid)).thenReturn(Optional.of(d));
        return d;
    }

    @Test
    void remainingIsAgreedMinusCollectedNeverNegative() {
        assertEquals(0, new BigDecimal("5000").compareTo(
                DepositLedgerService.remaining(new BigDecimal("20000"), new BigDecimal("15000"))));
        assertEquals(0, BigDecimal.ZERO.compareTo(
                DepositLedgerService.remaining(new BigDecimal("100"), new BigDecimal("500"))));
        assertNull(DepositLedgerService.remaining(null, BigDecimal.TEN));
    }

    @Test
    void theRestPaidLaterIsAddedAndWritten() {
        TenantDeposit d = held("15000");

        var out = service.addPayment(mid, req("5000", "Paid in cash"));

        assertEquals(0, new BigDecimal("20000").compareTo(d.getAmount()));
        assertEquals(0, BigDecimal.ZERO.compareTo(out.remaining()));
        ArgumentCaptor<TenantDepositEntry> e = ArgumentCaptor.forClass(TenantDepositEntry.class);
        verify(entries).save(e.capture());
        assertEquals(TenantDepositEntry.Kind.RECEIVED, e.getValue().getKind());
        assertEquals(0, new BigDecimal("5000").compareTo(e.getValue().getAmount()));
    }

    @Test
    void theFirstPaymentCreatesTheDeposit() {
        when(deposits.findByMembershipId(mid)).thenReturn(Optional.empty());
        service.addPayment(mid, req("8000", null));
        ArgumentCaptor<TenantDeposit> d = ArgumentCaptor.forClass(TenantDeposit.class);
        verify(deposits).saveAndFlush(d.capture());
        assertEquals(0, new BigDecimal("8000").compareTo(d.getValue().getAmount()));
        assertEquals(DepositStatus.HELD, d.getValue().getStatus());
    }

    @Test
    void moreThanAgreedIsRefused() {
        held("18000");
        InvalidOperationException ex = assertThrows(InvalidOperationException.class,
                () -> service.addPayment(mid, req("5000", null)));
        assertTrue(ex.getMessage().contains("agreed"));
    }

    @Test
    void aCorrectionNeedsAReasonAndStoresTheChange() {
        TenantDeposit d = held("15000");
        assertThrows(InvalidOperationException.class, () -> service.correct(mid, req("12000", " ")));

        service.correct(mid, req("12000", "Typed 15000 by mistake"));

        assertEquals(0, new BigDecimal("12000").compareTo(d.getAmount()));
        ArgumentCaptor<TenantDepositEntry> e = ArgumentCaptor.forClass(TenantDepositEntry.class);
        verify(entries).save(e.capture());
        assertEquals(TenantDepositEntry.Kind.CORRECTION, e.getValue().getKind());
        assertEquals(0, new BigDecimal("-3000").compareTo(e.getValue().getAmount()));
    }

    @Test
    void theAgreedAmountCanChange() {
        held("15000");
        var out = service.setAgreed(mid, req("25000", null));
        assertEquals(0, new BigDecimal("25000").compareTo(membership.getAgreedDepositAmount()));
        assertEquals(0, new BigDecimal("10000").compareTo(out.remaining()));
    }

    @Test
    void nothingChangesAfterMoveOutOrSettlement() {
        TenantDeposit d = held("15000");
        d.setStatus(DepositStatus.REFUNDED_FULL);
        assertThrows(InvalidOperationException.class, () -> service.addPayment(mid, req("100", null)));

        d.setStatus(DepositStatus.HELD);
        membership.setStatus(MembershipStatus.TERMINATED);
        assertThrows(InvalidOperationException.class, () -> service.correct(mid, req("100", "x")));
        assertFalse(service.ledger(mid).editable());
    }
}
