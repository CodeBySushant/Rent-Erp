package com.renterp.domain.billing.service;

import com.renterp.common.exception.ApiException;
import com.renterp.domain.billing.dto.BillLineItem;
import com.renterp.domain.billing.entity.BillCarryForward;
import com.renterp.domain.billing.entity.TenantBill;
import com.renterp.domain.billing.repository.BillCarryForwardRepository;
import com.renterp.domain.billing.repository.TenantBillRepository;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Batch 32: carry forward unpaid balances.
 *
 * <p>When a month's bill is sent, whatever is still unpaid on the tenant's older
 * bills moves onto it as "Previous balance (month)":
 * <ul>
 *   <li>the older bill keeps its charges and payments, its balance becomes 0 and
 *       it is marked CARRIED_FORWARD with a link to the new bill;</li>
 *   <li>the new bill's total grows by the carried amount, kept apart in
 *       {@code carriedInAmount} so it is never counted as new charges or income;</li>
 *   <li>every move is a {@link BillCarryForward} row (the audit trail); the
 *       database allows one active move per older bill, so it never happens twice.</li>
 * </ul>
 *
 * <p>The draft only <i>previews</i> the lines (nothing is locked or moved); sending
 * locks the older bills and recomputes the amounts from their balances at that
 * moment, so a payment made between draft and send is respected. Locks are always
 * taken older bill first, then newer, the same order payments use.
 */
@Service
public class CarryForwardService {

    private static final Logger log = LogManager.getLogger(CarryForwardService.class);

    private final TenantBillRepository bills;
    private final BillCarryForwardRepository carries;

    public CarryForwardService(TenantBillRepository bills, BillCarryForwardRepository carries) {
        this.bills = bills;
        this.carries = carries;
    }

    /** One preview line: an older bill and what it still owes. */
    public record Carry(UUID fromBillId, String fromMonthBs, BigDecimal amount, boolean includesEarlier) {}

    /** What would be carried onto a new {@code month} bill of this tenancy (no locks, no changes). */
    public List<Carry> preview(UUID membershipId, String month) {
        List<Carry> out = new ArrayList<>();
        for (TenantBill b : bills.findCarryable(membershipId, month)) {
            out.add(new Carry(b.getId(), b.getBillingMonthBs(), b.getBalanceDue(), b.carriedInUnpaid().signum() > 0));
        }
        return out;
    }

    /** The preview lines for a draft bill. */
    public static List<BillLineItem> lines(List<Carry> carried) {
        List<BillLineItem> out = new ArrayList<>(carried.size());
        for (Carry c : carried) {
            out.add(BillLineItem.carried(c.fromBillId(), c.fromMonthBs(), c.amount(),
                    c.includesEarlier() ? "unpaid from " + c.fromMonthBs() + " (includes earlier months)"
                            : "unpaid from " + c.fromMonthBs()));
        }
        return out;
    }

    public static BigDecimal sum(List<Carry> carried) {
        return carried.stream().map(Carry::amount).reduce(BigDecimal.ZERO, BigDecimal::add)
                .setScale(2, RoundingMode.HALF_UP);
    }

    /**
     * Sending a bill: lock the tenancy's older unpaid bills, move their balances
     * onto {@code bill} and rewrite its "Previous balance" lines and totals from
     * the locked amounts. Must run inside the sending transaction.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void carryInto(TenantBill bill) {
        carryInto(bill, bill.getBillingMonthBs());
    }

    /**
     * Batch 38: a settlement bill takes every other unpaid bill of the tenancy,
     * the vacate month's own bill included (CR-17: once the settlement bill is
     * sent the older bills lock and their balance moves onto it).
     */
    public static final String ALL_MONTHS = "9999-99";

    /** As {@link #carryInto(TenantBill)}, taking unpaid bills of months before {@code beforeMonth}. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void carryInto(TenantBill bill, String beforeMonth) {
        // Older bills first (lock order: older, then newer).
        List<TenantBill> older = new ArrayList<>();
        for (TenantBill locked : bills.findCarryableForUpdate(bill.getMembershipId(), beforeMonth)) {
            if (!locked.getId().equals(bill.getId())) {
                older.add(locked);
            }
        }

        // Drop the draft's preview lines, then add the real ones.
        BigDecimal previewed = bill.getCarriedInAmount() == null ? BigDecimal.ZERO : bill.getCarriedInAmount();
        List<BillLineItem> items = new ArrayList<>();
        for (BillLineItem l : bill.getLineItems()) {
            if (!l.carriedLine()) items.add(l);
        }
        BigDecimal carried = BigDecimal.ZERO;
        for (TenantBill from : older) {
            BigDecimal amount = from.getBalanceDue().setScale(2, RoundingMode.HALF_UP);
            boolean includesEarlier = from.carriedInUnpaid().signum() > 0;
            if (carries.findFirstByFromBillIdAndStatus(from.getId(), BillCarryForward.Status.ACTIVE).isPresent()) {
                continue;   // belt and braces; uq_carry_from_active is the hard guarantee
            }
            carries.save(BillCarryForward.builder()
                    .propertyId(from.getPropertyId())
                    .membershipId(from.getMembershipId())
                    .fromBillId(from.getId())
                    .toBillId(bill.getId())
                    .fromMonthBs(from.getBillingMonthBs())
                    .amount(amount)
                    .build());
            from.setCarriedToBillId(bill.getId());
            from.setCarriedOutAmount(amount);
            from.setBalanceDue(BigDecimal.ZERO.setScale(2));
            from.setPaymentStatus(TenantBill.PaymentStatus.CARRIED_FORWARD);
            bills.save(from);
            items.add(BillLineItem.carried(from.getId(), from.getBillingMonthBs(), amount,
                    includesEarlier
                            ? "unpaid from " + from.getBillingMonthBs() + " (includes earlier months)"
                            : "unpaid from " + from.getBillingMonthBs()));
            carried = carried.add(amount);
            log.info("Balance carried forward — from bill: {} ({}), to bill: {}, amount: {}",
                    from.getId(), from.getBillingMonthBs(), bill.getId(), amount);
        }

        BigDecimal total = bill.getTotalDue().subtract(previewed).add(carried).setScale(2, RoundingMode.HALF_UP);
        bill.setLineItems(items);
        bill.setCarriedInAmount(carried.setScale(2, RoundingMode.HALF_UP));
        bill.setTotalDue(total);
        BigDecimal balance = total.subtract(bill.getAmountPaid());
        bill.setBalanceDue(balance.signum() < 0 ? BigDecimal.ZERO.setScale(2) : balance);
        bills.save(bill);
    }

    /**
     * A sent bill is cancelled (its run is cancelled): every balance carried onto
     * it goes back to the older bill it came from, and the moves are marked
     * REVERSED. The older bills are open and payable again.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void reverseInto(TenantBill bill, String reason) {
        for (BillCarryForward c : carries.findByToBillIdAndStatus(bill.getId(), BillCarryForward.Status.ACTIVE)) {
            TenantBill from = bills.findByIdForUpdate(c.getFromBillId()).orElse(null);
            if (from != null && bill.getId().equals(from.getCarriedToBillId())) {
                from.setBalanceDue(c.getAmount());
                from.setCarriedToBillId(null);
                from.setCarriedOutAmount(null);
                from.setPaymentStatus(from.getAmountPaid().signum() > 0
                        ? TenantBill.PaymentStatus.PARTIAL : TenantBill.PaymentStatus.UNPAID);
                bills.save(from);
            }
            c.setStatus(BillCarryForward.Status.REVERSED);
            c.setReversedAt(Instant.now());
            c.setReversalReason(reason);
            carries.save(c);
            log.info("Carry-forward reversed — from bill: {}, to bill: {}, amount: {}",
                    c.getFromBillId(), bill.getId(), c.getAmount());
        }
    }

    /**
     * A bill holding carried money was replaced by a corrected copy (cancel and
     * regenerate): the moves now point at the replacement.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void repoint(TenantBill from, TenantBill to) {
        for (BillCarryForward c : carries.findByToBillIdAndStatus(from.getId(), BillCarryForward.Status.ACTIVE)) {
            c.setToBillId(to.getId());
            carries.save(c);
        }
        for (TenantBill older : bills.findByCarriedToBillId(from.getId())) {
            older.setCarriedToBillId(to.getId());
            bills.save(older);
        }
    }

    /**
     * The bill that holds a bill's money now: the bill itself, or the bill it
     * was carried to (following the chain), locked. Used when a receipt sent for
     * an older bill is approved after that bill was carried forward.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public TenantBill holderForUpdate(TenantBill bill) {
        TenantBill current = bill;
        for (int hops = 0; current.getCarriedToBillId() != null; hops++) {
            if (hops > 120) {
                throw ApiException.conflict("CARRY_CHAIN_BROKEN", "This bill's balance cannot be traced.");
            }
            UUID next = current.getCarriedToBillId();
            current = bills.findByIdForUpdate(next)
                    .orElseThrow(() -> ApiException.notFound("BILL_NOT_FOUND", "Bill not found."));
        }
        return current;
    }
}
