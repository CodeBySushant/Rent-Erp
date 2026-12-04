package com.renterp.domain.tenantfinance.dto;

import com.renterp.domain.tenantfinance.entity.TenantDepositEntry;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * GET /memberships/{mid}/deposit-ledger: the agreed deposit, what was collected,
 * what is still to collect, and the history (newest first).
 *
 * @param status   HELD while the tenant stays; REFUNDED_* / FORFEITED / APPLIED_TO_BALANCE
 *                 after move-out; null when nothing was collected yet
 * @param editable true while the deposit can still be changed (the tenancy is open and
 *                 the deposit is not settled)
 */
public record DepositLedgerResponse(UUID membershipId, BigDecimal agreed, BigDecimal collected,
                                    BigDecimal remaining, String status, boolean editable,
                                    List<Entry> entries) {

    public record Entry(UUID id, String kind, BigDecimal amount, String dateBs, String note, Instant createdAt) {
        public static Entry from(TenantDepositEntry e) {
            return new Entry(e.getId(), e.getKind().name(), e.getAmount(), e.getDateBs(), e.getNote(),
                    e.getCreatedAt());
        }
    }
}
