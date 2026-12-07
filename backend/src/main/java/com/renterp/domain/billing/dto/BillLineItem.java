package com.renterp.domain.billing.dto;

import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * One display line on a tenant bill, stored inside {@code tenant_bills.line_items} JSONB.
 * Display/audit snapshot only — never filtered on; the authoritative per-component amounts
 * live in the bill's typed columns.
 */
@Data
@NoArgsConstructor
public class BillLineItem {

    private String label;        // "Rent", "Electricity (main meter share)", "Internet", ...
    private String type;         // RENT | ELECTRICITY | WATER | CHARGE | ADJUSTMENT | PREVIOUS_BALANCE | ADVANCE | TDS | ROUNDING
    private BigDecimal quantity; // e.g. prorated day fraction or unit count; null when not applicable
    private BigDecimal rate;     // per-unit / per-day rate; null when not applicable
    private BigDecimal amount;   // signed: positive = charge, negative = credit/deduction
    private String note;         // free-text explanation (e.g. "prorated 12/30 days", B2 date-range note)

    /** Batch 32: on a carried "Previous balance" line, the older bill it came from. */
    private UUID sourceBillId;
    /** Batch 32: that bill's month, "2083-07". */
    private String sourceMonthBs;

    public BillLineItem(String label, String type, BigDecimal quantity, BigDecimal rate,
                        BigDecimal amount, String note) {
        this.label = label;
        this.type = type;
        this.quantity = quantity;
        this.rate = rate;
        this.amount = amount;
        this.note = note;
    }

    public static BillLineItem of(String label, String type, BigDecimal amount, String note) {
        return new BillLineItem(label, type, null, null, amount, note);
    }

    /** Batch 32: "Previous balance" carried from an older bill. */
    public static BillLineItem carried(UUID fromBillId, String fromMonthBs, BigDecimal amount, String note) {
        BillLineItem l = new BillLineItem("Previous balance", "PREVIOUS_BALANCE", null, null, amount, note);
        l.setSourceBillId(fromBillId);
        l.setSourceMonthBs(fromMonthBs);
        return l;
    }

    /** True for a line added by carry-forward (not the opening balance). */
    public boolean carriedLine() {
        return sourceBillId != null;
    }
}
