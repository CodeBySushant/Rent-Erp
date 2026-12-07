package com.renterp.domain.billing.service;

import com.renterp.domain.billing.dto.BillLineItem;
import com.renterp.domain.billing.entity.BillCarryForward;
import com.renterp.domain.billing.entity.TenantBill;
import com.renterp.domain.billing.repository.BillCarryForwardRepository;
import com.renterp.domain.billing.repository.TenantBillRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/** Batch 32: unpaid balances move onto the next bill as "Previous balance". */
class CarryForwardServiceTest {

    private final TenantBillRepository bills = mock(TenantBillRepository.class);
    private final BillCarryForwardRepository carries = mock(BillCarryForwardRepository.class);
    private final CarryForwardService service = new CarryForwardService(bills, carries);

    private final UUID membership = UUID.randomUUID();
    private final UUID property = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        when(carries.save(any(BillCarryForward.class))).thenAnswer(i -> i.getArgument(0));
        when(bills.save(any(TenantBill.class))).thenAnswer(i -> i.getArgument(0));
        when(carries.findFirstByFromBillIdAndStatus(any(), any())).thenReturn(Optional.empty());
    }

    static BigDecimal rs(String v) {
        return new BigDecimal(v).setScale(2);
    }

    /** An issued bill: {@code total} billed, {@code paid} paid. */
    TenantBill issued(String month, String total, String paid) {
        TenantBill b = TenantBill.builder().propertyId(property).membershipId(membership).billingMonthBs(month)
                .totalDue(rs(total)).amountPaid(rs(paid)).balanceDue(rs(total).subtract(rs(paid)))
                .paymentStatus(rs(paid).signum() == 0 ? TenantBill.PaymentStatus.UNPAID : TenantBill.PaymentStatus.PARTIAL)
                .status(TenantBill.Status.ISSUED).lineItems(new ArrayList<>())
                .build();
        b.setId(UUID.randomUUID());
        return b;
    }

    /** A new month's bill being sent: {@code total} of its own charges, nothing paid. */
    TenantBill sending(String month, String total) {
        TenantBill b = issued(month, total, "0");
        b.setStatus(TenantBill.Status.DRAFT);
        b.getLineItems().add(BillLineItem.of("Rent", "RENT", rs(total), null));
        return b;
    }

    @Test
    void aPartPaidBillCarriesOnlyWhatIsStillOwed() {
        TenantBill jan = issued("2083-09", "10000", "6575");
        TenantBill feb = sending("2083-10", "10000");
        when(bills.findCarryableForUpdate(membership, "2083-10")).thenReturn(List.of(jan));

        service.carryInto(feb);

        assertThat(feb.getCarriedInAmount()).isEqualByComparingTo("3425");
        assertThat(feb.getTotalDue()).isEqualByComparingTo("13425");
        assertThat(feb.getBalanceDue()).isEqualByComparingTo("13425");
        assertThat(feb.newCharges()).isEqualByComparingTo("10000");
        BillLineItem line = feb.getLineItems().get(1);
        assertThat(line.getType()).isEqualTo("PREVIOUS_BALANCE");
        assertThat(line.getSourceBillId()).isEqualTo(jan.getId());
        assertThat(line.getSourceMonthBs()).isEqualTo("2083-09");
        assertThat(line.getAmount()).isEqualByComparingTo("3425");

        // The January bill keeps its charges and payments; only its balance moved.
        assertThat(jan.getTotalDue()).isEqualByComparingTo("10000");
        assertThat(jan.getAmountPaid()).isEqualByComparingTo("6575");
        assertThat(jan.getBalanceDue()).isEqualByComparingTo("0");
        assertThat(jan.getPaymentStatus()).isEqualTo(TenantBill.PaymentStatus.CARRIED_FORWARD);
        assertThat(jan.getCarriedToBillId()).isEqualTo(feb.getId());
        assertThat(jan.getCarriedOutAmount()).isEqualByComparingTo("3425");

        ArgumentCaptor<BillCarryForward> row = ArgumentCaptor.forClass(BillCarryForward.class);
        verify(carries).save(row.capture());
        assertThat(row.getValue().getFromBillId()).isEqualTo(jan.getId());
        assertThat(row.getValue().getToBillId()).isEqualTo(feb.getId());
        assertThat(row.getValue().getFromMonthBs()).isEqualTo("2083-09");
        assertThat(row.getValue().getAmount()).isEqualByComparingTo("3425");
        assertThat(row.getValue().getStatus()).isEqualTo(BillCarryForward.Status.ACTIVE);
    }

    @Test
    void anUnpaidBillCarriesItsWholeBalance() {
        TenantBill jan = issued("2083-09", "8425", "0");
        TenantBill feb = sending("2083-10", "8000");
        when(bills.findCarryableForUpdate(membership, "2083-10")).thenReturn(List.of(jan));

        service.carryInto(feb);

        assertThat(feb.getTotalDue()).isEqualByComparingTo("16425");
        assertThat(jan.getCarriedOutAmount()).isEqualByComparingTo("8425");
        assertThat(jan.getBalanceDue()).isEqualByComparingTo("0");
    }

    @Test
    void severalOldBillsAreCarriedOldestFirst() {
        TenantBill sep = issued("2083-07", "9000", "4000");
        TenantBill oct = issued("2083-08", "9500", "0");
        TenantBill nov = sending("2083-09", "9000");
        when(bills.findCarryableForUpdate(membership, "2083-09")).thenReturn(List.of(sep, oct));

        service.carryInto(nov);

        assertThat(nov.getCarriedInAmount()).isEqualByComparingTo("14500");
        assertThat(nov.getTotalDue()).isEqualByComparingTo("23500");
        assertThat(nov.getLineItems()).extracting(BillLineItem::getSourceMonthBs)
                .containsExactly(null, "2083-07", "2083-08");
        verify(carries, times(2)).save(any(BillCarryForward.class));
    }

    @Test
    void aBillHoldingEarlierMoneyCarriesItAllAndSaysSo() {
        // Mangsir took Kartik's 3,425; nothing paid. Poush gets all of Mangsir's balance.
        TenantBill mangsir = issued("2083-08", "13425", "0");
        mangsir.setCarriedInAmount(rs("3425"));
        TenantBill poush = sending("2083-09", "10000");
        when(bills.findCarryableForUpdate(membership, "2083-09")).thenReturn(List.of(mangsir));

        service.carryInto(poush);

        assertThat(poush.getTotalDue()).isEqualByComparingTo("23425");
        assertThat(poush.newCharges()).isEqualByComparingTo("10000");
        assertThat(poush.getLineItems().get(1).getNote()).contains("includes earlier months");
    }

    @Test
    void theDraftPreviewIsReplacedNotAddedTwice() {
        // Draft showed 3,425; 2,425 was paid on January before the bill was sent.
        TenantBill jan = issued("2083-09", "10000", "9000");
        TenantBill feb = sending("2083-10", "10000");
        feb.getLineItems().add(BillLineItem.carried(jan.getId(), "2083-09", rs("3425"), "unpaid from 2083-09"));
        feb.setCarriedInAmount(rs("3425"));
        feb.setTotalDue(rs("13425"));
        feb.setBalanceDue(rs("13425"));
        when(bills.findCarryableForUpdate(membership, "2083-10")).thenReturn(List.of(jan));

        service.carryInto(feb);

        assertThat(feb.getTotalDue()).isEqualByComparingTo("11000");
        assertThat(feb.getCarriedInAmount()).isEqualByComparingTo("1000");
        assertThat(feb.getLineItems()).filteredOn(BillLineItem::carriedLine).hasSize(1);
    }

    @Test
    void anOldBillPaidBeforeSendingDropsThePreview() {
        TenantBill feb = sending("2083-10", "10000");
        feb.getLineItems().add(BillLineItem.carried(UUID.randomUUID(), "2083-09", rs("3425"), null));
        feb.setCarriedInAmount(rs("3425"));
        feb.setTotalDue(rs("13425"));
        when(bills.findCarryableForUpdate(membership, "2083-10")).thenReturn(List.of());

        service.carryInto(feb);

        assertThat(feb.getTotalDue()).isEqualByComparingTo("10000");
        assertThat(feb.getCarriedInAmount()).isEqualByComparingTo("0");
        assertThat(feb.getLineItems()).noneMatch(BillLineItem::carriedLine);
        verify(carries, never()).save(any());
    }

    @Test
    void aBillAlreadyCarriedIsNeverCarriedAgain() {
        TenantBill jan = issued("2083-09", "10000", "0");
        TenantBill feb = sending("2083-10", "10000");
        when(bills.findCarryableForUpdate(membership, "2083-10")).thenReturn(List.of(jan));
        when(carries.findFirstByFromBillIdAndStatus(jan.getId(), BillCarryForward.Status.ACTIVE))
                .thenReturn(Optional.of(BillCarryForward.builder().build()));

        service.carryInto(feb);

        assertThat(feb.getTotalDue()).isEqualByComparingTo("10000");
        assertThat(jan.getCarriedToBillId()).isNull();
        verify(carries, never()).save(any());
    }

    @Test
    void cancellingTheNewBillGivesTheBalanceBack() {
        TenantBill jan = issued("2083-09", "10000", "6575");
        TenantBill feb = sending("2083-10", "10000");
        when(bills.findCarryableForUpdate(membership, "2083-10")).thenReturn(List.of(jan));
        service.carryInto(feb);
        ArgumentCaptor<BillCarryForward> row = ArgumentCaptor.forClass(BillCarryForward.class);
        verify(carries).save(row.capture());
        BillCarryForward move = row.getValue();
        when(carries.findByToBillIdAndStatus(feb.getId(), BillCarryForward.Status.ACTIVE)).thenReturn(List.of(move));
        when(bills.findByIdForUpdate(jan.getId())).thenReturn(Optional.of(jan));

        service.reverseInto(feb, "wrong month");

        assertThat(jan.getBalanceDue()).isEqualByComparingTo("3425");
        assertThat(jan.getPaymentStatus()).isEqualTo(TenantBill.PaymentStatus.PARTIAL);
        assertThat(jan.getCarriedToBillId()).isNull();
        assertThat(jan.getCarriedOutAmount()).isNull();
        assertThat(move.getStatus()).isEqualTo(BillCarryForward.Status.REVERSED);
        assertThat(move.getReversalReason()).isEqualTo("wrong month");
        assertThat(move.getReversedAt()).isNotNull();
    }

    @Test
    void aCorrectedCopyTakesOverTheCarriedMoney() {
        TenantBill jan = issued("2083-09", "10000", "0");
        TenantBill feb = sending("2083-10", "10000");
        TenantBill febFixed = sending("2083-10", "9500");
        jan.setCarriedToBillId(feb.getId());
        BillCarryForward move = BillCarryForward.builder().fromBillId(jan.getId()).toBillId(feb.getId())
                .amount(rs("10000")).build();
        when(carries.findByToBillIdAndStatus(feb.getId(), BillCarryForward.Status.ACTIVE)).thenReturn(List.of(move));
        when(bills.findByCarriedToBillId(feb.getId())).thenReturn(List.of(jan));

        service.repoint(feb, febFixed);

        assertThat(move.getToBillId()).isEqualTo(febFixed.getId());
        assertThat(jan.getCarriedToBillId()).isEqualTo(febFixed.getId());
    }

    @Test
    void theHolderFollowsTheCarryChain() {
        TenantBill kartik = issued("2083-07", "9000", "0");
        TenantBill mangsir = issued("2083-08", "18000", "0");
        TenantBill poush = issued("2083-09", "27000", "0");
        kartik.setCarriedToBillId(mangsir.getId());
        mangsir.setCarriedToBillId(poush.getId());
        when(bills.findByIdForUpdate(mangsir.getId())).thenReturn(Optional.of(mangsir));
        when(bills.findByIdForUpdate(poush.getId())).thenReturn(Optional.of(poush));

        assertThat(service.holderForUpdate(kartik)).isSameAs(poush);
        assertThat(service.holderForUpdate(poush)).isSameAs(poush);
    }

    @Test
    void thePreviewListsWhatIsStillOwed() {
        TenantBill jan = issued("2083-09", "10000", "6575");
        when(bills.findCarryable(membership, "2083-10")).thenReturn(List.of(jan));

        List<CarryForwardService.Carry> preview = service.preview(membership, "2083-10");

        assertThat(CarryForwardService.sum(preview)).isEqualByComparingTo("3425");
        assertThat(CarryForwardService.lines(preview)).singleElement()
                .satisfies(l -> {
                    assertThat(l.getLabel()).isEqualTo("Previous balance");
                    assertThat(l.getSourceBillId()).isEqualTo(jan.getId());
                });
        verifyNoInteractions(carries);
    }

    @Test
    void paymentsPayCarriedMoneyFirst() {
        TenantBill feb = issued("2083-10", "13425", "5000");
        feb.setCarriedInAmount(rs("3425"));
        assertThat(feb.carriedInUnpaid()).isEqualByComparingTo("0");
        assertThat(feb.ownUnpaid()).isEqualByComparingTo("8425");

        TenantBill feb2 = issued("2083-10", "13425", "1000");
        feb2.setCarriedInAmount(rs("3425"));
        assertThat(feb2.carriedInUnpaid()).isEqualByComparingTo("2425");
        assertThat(feb2.ownUnpaid()).isEqualByComparingTo("10000");
    }
}
