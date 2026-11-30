package com.renterp.domain.tenantfinance.service;

import com.renterp.domain.billing.entity.TenantBill;
import com.renterp.domain.billing.repository.TenantBillRepository;
import com.renterp.domain.moveout.entity.MoveOut;
import com.renterp.domain.moveout.repository.MoveOutRepository;
import com.renterp.domain.tenantfinance.dto.AdvanceLedgerResponse;
import com.renterp.domain.tenantfinance.entity.TenantAdvanceRent;
import com.renterp.domain.tenantfinance.entity.TenantAdvanceRent.AdvanceStatus;
import com.renterp.domain.tenantfinance.repository.TenantAdvanceRentRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** The advance ledger: received − used on live bills − refunded (V34). */
class AdvanceLedgerServiceTest {

    private final UUID mid = UUID.randomUUID();
    private TenantAdvanceRentRepository advances;
    private TenantBillRepository bills;
    private MoveOutRepository moveOuts;
    private AdvanceLedgerService service;

    @BeforeEach
    void setUp() {
        advances = mock(TenantAdvanceRentRepository.class);
        bills = mock(TenantBillRepository.class);
        moveOuts = mock(MoveOutRepository.class);
        service = new AdvanceLedgerService(advances, bills, moveOuts);
        when(moveOuts.findByMembershipIdAndStatus(mid, MoveOut.Status.SETTLED)).thenReturn(List.of());
        when(bills.findByMembershipIdAndStatusNot(mid, TenantBill.Status.CANCELLED)).thenReturn(List.of());
    }

    private TenantAdvanceRent advance(String amount) {
        return TenantAdvanceRent.builder().membershipId(mid).amount(new BigDecimal(amount))
                .monthsCovered((short) 1).coveredFromBs("2083-05-30").coveredToBs("2083-06-29")
                .status(AdvanceStatus.HELD).build();
    }

    private TenantBill bill(String month, String advanceApplied, boolean finalBill) {
        return TenantBill.builder().membershipId(mid).billingMonthBs(month).generatedAtBs(month + "-01")
                .advanceAppliedAmount(new BigDecimal(advanceApplied)).finalBill(finalBill).build();
    }

    @Test
    void regularBillsLeaveTheWholeAdvanceUnused() {
        when(advances.findByMembershipIdOrderByCoveredFromBsAsc(mid)).thenReturn(List.of(advance("15000")));
        when(bills.findByMembershipIdAndStatusNot(mid, TenantBill.Status.CANCELLED))
                .thenReturn(List.of(bill("2083-06", "0", false), bill("2083-07", "0", false)));
        assertEquals(0, new BigDecimal("15000").compareTo(service.available(mid)));
        assertFalse(service.hasFinalBill(mid));
    }

    @Test
    void oldConsumptionIsKeptAndTheFinalBillUsesTheRestOnce() {
        when(advances.findByMembershipIdOrderByCoveredFromBsAsc(mid)).thenReturn(List.of(advance("20000")));
        when(bills.findByMembershipIdAndStatusNot(mid, TenantBill.Status.CANCELLED))
                .thenReturn(List.of(bill("2083-06", "10000", false), bill("2083-09", "8000", true)));
        assertEquals(0, new BigDecimal("2000").compareTo(service.available(mid)));
        assertTrue(service.hasFinalBill(mid));

        AdvanceLedgerResponse l = service.ledger(mid);
        assertEquals(3, l.entries().size());
        assertEquals("RECEIVED", l.entries().get(0).type());
        assertTrue(l.entries().get(2).finalBill());
        assertEquals("Last month's rent", l.entries().get(2).note());
    }

    @Test
    void refundAtSettlementLeavesNothingAndClosesTheRecords() {
        TenantAdvanceRent a = advance("15000");
        when(advances.findByMembershipIdOrderByCoveredFromBsAsc(mid)).thenReturn(List.of(a));
        when(bills.findByMembershipIdAndStatusNot(mid, TenantBill.Status.CANCELLED))
                .thenReturn(List.of(bill("2083-09", "10000", true)));
        MoveOut settled = MoveOut.builder().membershipId(mid).status(MoveOut.Status.SETTLED)
                .movedOutBs("2083-09-15").advanceRefund(new BigDecimal("5000")).build();
        when(moveOuts.findByMembershipIdAndStatus(mid, MoveOut.Status.SETTLED)).thenReturn(List.of(settled));

        assertEquals(0, BigDecimal.ZERO.compareTo(service.available(mid)));
        assertEquals("REFUNDED", service.ledger(mid).entries().get(2).type());

        service.closeAtSettlement(mid, new BigDecimal("5000"));
        assertEquals(AdvanceStatus.REFUNDED, a.getStatus());
        verify(advances).save(a);
    }

    @Test
    void allUsedClosesAsConsumed() {
        TenantAdvanceRent a = advance("10000");
        when(advances.findByMembershipIdOrderByCoveredFromBsAsc(mid)).thenReturn(List.of(a));
        service.closeAtSettlement(mid, BigDecimal.ZERO);
        assertEquals(AdvanceStatus.CONSUMED, a.getStatus());
    }
}
