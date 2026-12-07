package com.renterp.domain.billing.service;

import com.renterp.common.exception.InvalidOperationException;
import com.renterp.domain.billing.dto.BillLineItem;
import com.renterp.domain.billing.dto.CancelBillingRunRequest;
import com.renterp.domain.billing.dto.CorrectBillRequest;
import com.renterp.domain.billing.entity.BillCorrection;
import com.renterp.domain.billing.entity.BillingRun;
import com.renterp.domain.billing.entity.TenantBill;
import com.renterp.domain.billing.entity.TenantBillAdjustment;
import com.renterp.domain.billing.repository.*;
import com.renterp.domain.charge.repository.ChargeTemplateRepository;
import com.renterp.domain.charge.service.TenantChargeService;
import com.renterp.domain.moveout.repository.MoveOutRepository;
import com.renterp.domain.notification.service.NotificationService;
import com.renterp.domain.property.repository.PropertyRepository;
import com.renterp.domain.structure.repository.RoomRepository;
import com.renterp.domain.tenancy.repository.RoomAssignmentRepository;
import com.renterp.domain.tenancy.repository.TenantPropertyMembershipRepository;
import com.renterp.domain.tenantfinance.repository.TenantOpeningBalanceRepository;
import com.renterp.domain.tenantfinance.service.AdvanceLedgerService;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/** Batch 32: corrections and run send / cancel with carried balances. */
class CarryForwardCorrectionAndRunTest {

    private final TenantBillRepository bills = mock(TenantBillRepository.class);
    private final TenantBillAdjustmentRepository adjustments = mock(TenantBillAdjustmentRepository.class);
    private final BillCorrectionRepository corrections = mock(BillCorrectionRepository.class);
    private final BillingRunRepository runs = mock(BillingRunRepository.class);
    private final CarryForwardService carryForward = mock(CarryForwardService.class);

    static BigDecimal rs(String v) {
        return new BigDecimal(v).setScale(2);
    }

    TenantBill bill(String month, String total, String paid) {
        TenantBill b = TenantBill.builder().propertyId(UUID.randomUUID()).membershipId(UUID.randomUUID())
                .billingRunId(UUID.randomUUID()).billingMonthBs(month).periodStartBs(month + "-01")
                .periodEndBs(month + "-30").generatedAtBs(month + "-01").dueDateBs(month + "-08")
                .totalDue(rs(total)).amountPaid(rs(paid)).balanceDue(rs(total).subtract(rs(paid)))
                .paymentStatus(rs(paid).signum() == 0 ? TenantBill.PaymentStatus.UNPAID : TenantBill.PaymentStatus.PARTIAL)
                .status(TenantBill.Status.ISSUED).lineItems(new ArrayList<>()).build();
        b.setId(UUID.randomUUID());
        when(bills.findById(b.getId())).thenReturn(Optional.of(b));
        return b;
    }

    // ── Corrections ───────────────────────────────────────────────────────────

    BillCorrectionService corrections() {
        when(corrections.save(any(BillCorrection.class))).thenAnswer(i -> i.getArgument(0));
        when(adjustments.save(any(TenantBillAdjustment.class))).thenAnswer(i -> i.getArgument(0));
        when(bills.saveAndFlush(any(TenantBill.class))).thenAnswer(i -> {
            TenantBill b = i.getArgument(0);
            if (b.getId() == null) b.setId(UUID.randomUUID());
            return b;
        });
        return new BillCorrectionService(bills, adjustments, corrections, runs, carryForward);
    }

    CorrectBillRequest delta(String amount) {
        CorrectBillRequest r = new CorrectBillRequest();
        r.setDeltaAmount(new BigDecimal(amount));
        r.setReason("meter typed wrong");
        return r;
    }

    @Test
    void correctingACarriedBillGoesOntoTheNextBill() {
        BillCorrectionService service = corrections();
        TenantBill kartik = bill("2083-07", "10000", "0");
        kartik.setCarriedToBillId(UUID.randomUUID());
        kartik.setCarriedOutAmount(rs("10000"));
        kartik.setBalanceDue(rs("0"));
        kartik.setPaymentStatus(TenantBill.PaymentStatus.CARRIED_FORWARD);

        service.correct(kartik.getId(), delta("-500"));

        ArgumentCaptor<TenantBillAdjustment> adj = ArgumentCaptor.forClass(TenantBillAdjustment.class);
        verify(adjustments).save(adj.capture());
        assertThat(adj.getValue().getAdjustmentType()).isEqualTo(TenantBillAdjustment.AdjustmentType.CREDIT);
        assertThat(adj.getValue().getAmount()).isEqualByComparingTo("500");
        assertThat(kartik.getStatus()).isEqualTo(TenantBill.Status.ISSUED);   // the old bill stands
        verify(carryForward, never()).repoint(any(), any());
    }

    @Test
    void aCorrectedCopyOfABillWithCarriedMoneyKeepsIt() {
        BillCorrectionService service = corrections();
        TenantBill mangsir = bill("2083-08", "13425", "0");
        mangsir.setCarriedInAmount(rs("3425"));
        mangsir.getLineItems().add(BillLineItem.carried(UUID.randomUUID(), "2083-07", rs("3425"), null));

        service.correct(mangsir.getId(), delta("-200"));

        ArgumentCaptor<TenantBill> saved = ArgumentCaptor.forClass(TenantBill.class);
        verify(bills, atLeast(2)).saveAndFlush(saved.capture());
        TenantBill copy = saved.getAllValues().stream().filter(b -> b != mangsir).findFirst().orElseThrow();
        assertThat(copy.getTotalDue()).isEqualByComparingTo("13225");
        assertThat(copy.getCarriedInAmount()).isEqualByComparingTo("3425");
        assertThat(copy.newCharges()).isEqualByComparingTo("9800");
        assertThat(copy.getLineItems()).anyMatch(BillLineItem::carriedLine);
        verify(carryForward).repoint(mangsir, copy);
    }

    // ── Send and cancel a run ─────────────────────────────────────────────────

    BillingRunService runService() {
        return new BillingRunService(mock(PropertyRepository.class), runs, bills,
                mock(BillingRunSegmentRepository.class), adjustments,
                mock(TenantPropertyMembershipRepository.class), mock(RoomAssignmentRepository.class),
                mock(ChargeTemplateRepository.class), mock(TenantOpeningBalanceRepository.class),
                mock(BillingRunProgressRepository.class), mock(ElectricityEngine.class),
                mock(BillingAsyncService.class), mock(NotificationService.class), mock(RoomRepository.class),
                mock(AdvanceLedgerService.class), mock(MoveOutRepository.class), mock(TenantChargeService.class),
                carryForward);
    }

    BillingRun run(String month, BillingRun.Status status, String totalBilled) {
        BillingRun r = BillingRun.builder().propertyId(UUID.randomUUID()).billingMonthBs(month)
                .status(status).tariffMode(BillingRun.TariffMode.FLAT_RATE).totalBilled(rs(totalBilled)).build();
        r.setId(UUID.randomUUID());
        when(runs.findById(r.getId())).thenReturn(Optional.of(r));
        when(runs.saveAndFlush(r)).thenReturn(r);
        return r;
    }

    @Test
    void sendingMovesOldBalancesAndTheRunTotalStaysNewCharges() {
        BillingRun mangsirRun = run("2083-08", BillingRun.Status.DRAFT, "10000");
        TenantBill draft = bill("2083-08", "13425", "0");
        draft.setStatus(TenantBill.Status.DRAFT);
        draft.setCarriedInAmount(rs("3425"));       // the draft's preview
        draft.setBillingRunId(mangsirRun.getId());
        when(bills.findByBillingRunId(mangsirRun.getId())).thenReturn(List.of(draft));

        runService().confirm(mangsirRun.getId(), null);   // B9: 13,425 - 3,425 = run total 10,000

        verify(carryForward).carryInto(draft);
        assertThat(draft.getStatus()).isEqualTo(TenantBill.Status.ISSUED);
        assertThat(mangsirRun.getStatus()).isEqualTo(BillingRun.Status.CONFIRMED);
        assertThat(mangsirRun.getTotalBilled()).isEqualByComparingTo("10000");
    }

    @Test
    void cancellingASentRunGivesCarriedBalancesBack() {
        BillingRun mangsirRun = run("2083-08", BillingRun.Status.CONFIRMED, "10000");
        TenantBill mangsir = bill("2083-08", "13425", "0");
        mangsir.setBillingRunId(mangsirRun.getId());
        when(bills.findByBillingRunId(mangsirRun.getId())).thenReturn(List.of(mangsir));
        CancelBillingRunRequest req = new CancelBillingRunRequest();
        req.setReason("wrong readings");

        runService().cancel(mangsirRun.getId(), req);

        verify(carryForward).reverseInto(eq(mangsir), contains("wrong readings"));
        assertThat(mangsir.getStatus()).isEqualTo(TenantBill.Status.CANCELLED);
    }

    @Test
    void aMonthWhoseBalanceMovedOnCannotBeCancelledFirst() {
        BillingRun kartikRun = run("2083-07", BillingRun.Status.CONFIRMED, "10000");
        TenantBill mangsir = bill("2083-08", "13425", "0");
        TenantBill kartik = bill("2083-07", "10000", "6575");
        kartik.setBillingRunId(kartikRun.getId());
        kartik.setCarriedToBillId(mangsir.getId());
        when(bills.findByBillingRunId(kartikRun.getId())).thenReturn(List.of(kartik));

        assertThatThrownBy(() -> runService().cancel(kartikRun.getId(), new CancelBillingRunRequest()))
                .isInstanceOf(InvalidOperationException.class)
                .hasMessageContaining("2083-08");
        assertThat(kartik.getStatus()).isEqualTo(TenantBill.Status.ISSUED);
        verify(carryForward, never()).reverseInto(any(), any());
    }
}
