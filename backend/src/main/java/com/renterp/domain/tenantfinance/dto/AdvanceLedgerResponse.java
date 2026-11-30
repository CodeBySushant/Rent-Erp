package com.renterp.domain.tenantfinance.dto;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

/**
 * A tenancy's advance history: every amount received, used on a bill or
 * refunded, and what is still unused.
 */
public record AdvanceLedgerResponse(BigDecimal received, BigDecimal applied, BigDecimal refunded,
                                    BigDecimal available, List<Entry> entries) {

    /** type: RECEIVED | APPLIED | REFUNDED. finalBill marks the last month's bill. */
    public record Entry(String type, String dateBs, BigDecimal amount, UUID billId, String billingMonthBs,
                        boolean finalBill, String note) {
    }
}
