package com.renterp.domain.moveout.dto;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

/**
 * Batch 38: the settlement event (CR-48): details, credits, meters, ad hoc
 * charges and the review of the settlement bill, then the bill itself once
 * generated, and one money summary (bill balance against what can be refunded).
 *
 * @param open      the owner can work on the settlement now (Path A: once approved;
 *                  B: once the vacate month's normal bill is sent; C: once the tenancy ended)
 * @param openNote  when not open, why
 * @param subMetered the property bills electricity from sub-meters (meters are closed one by one)
 * @param suggestedMoveOutCharge batch 42: the property's usual move-out charge, offered while no charge
 *                  of that name is on the settlement and no bill was made; null otherwise
 */
public record SettlementResponse(UUID moveOutId, UUID membershipId, String tenantName, String rooms, String path,
                                 String status, String vacateBs, boolean open, String openNote, boolean subMetered,
                                 List<RentLine> rent, List<MeterLine> meters, List<ChargeLine> charges,
                                 BigDecimal carriedPreview, BigDecimal advanceAvailable, BigDecimal defaultRate,
                                 Preview preview, Bill bill, Money money, BigDecimal suggestedMoveOutCharge) {

    /** A month's rent: charged for unbilled days up to the vacate date, or credited for prepaid days after it. */
    public record RentLine(String monthBs, int days, int daysInMonth, BigDecimal amount, boolean credit) {}

    /**
     * One of the leaver's meters.
     *
     * @param mode            how the owner closed it (null while not decided)
     * @param readingState    the closing reading: DONE, WAITING_APPROVAL, WAITING (task open), NONE
     * @param estimateUnits   CR-49 estimate, null when not possible (no earlier month to average)
     * @param unchargedDays   MR-010: days of electricity Proceed without reading leaves uncharged
     */
    public record MeterLine(UUID meterId, String label, String mode, String fromBs, String toBs, BigDecimal units,
                            BigDecimal amount, String basis, String readingState, BigDecimal readingValue,
                            String readingDateBs, UUID taskId, BigDecimal estimateUnits, String estimateBasis,
                            int unchargedDays) {}

    public record ChargeLine(UUID id, String description, BigDecimal amount) {}

    /** What the settlement bill will be with the current choices (before it is generated). */
    public record Preview(BigDecimal rentCharged, BigDecimal electricity, BigDecimal charges, BigDecimal carried,
                          BigDecimal rentCredit, BigDecimal advanceCredit, BigDecimal total,
                          BigDecimal refundableCredit, boolean ready, String notReadyReason,
                          BigDecimal creditUsed, BigDecimal creditLeft) {}

    public record Bill(UUID id, String status, BigDecimal totalDue, BigDecimal amountPaid, BigDecimal balanceDue) {}

    /**
     * One summary (CR-15: the deposit never pays bills). {@code netPosition}
     * is refundable minus the settlement bill's balance: positive means the
     * owner owes the tenant, negative that the tenant still owes.
     */
    public record Money(BigDecimal depositHeld, BigDecimal advanceLeft, BigDecimal refundableCredit,
                        BigDecimal refunded, BigDecimal refundable, BigDecimal pendingRefund,
                        BigDecimal billBalance, BigDecimal netPosition) {}
}
