package com.renterp.domain.tenantfinance.entity;

import jakarta.persistence.*;
import lombok.*;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/** One line of a tenancy's deposit history (V37). Never changed once written. */
@Entity
@Table(name = "tenant_deposit_entries")
@Getter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class TenantDepositEntry {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(columnDefinition = "uuid", updatable = false, nullable = false)
    private UUID id;

    @Column(name = "membership_id", nullable = false, columnDefinition = "uuid", updatable = false)
    private UUID membershipId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20, updatable = false)
    private Kind kind;

    /** RECEIVED: money in. CORRECTION: change to the collected total. AGREED: the new agreed amount. */
    @Column(nullable = false, precision = 10, scale = 2, updatable = false)
    private BigDecimal amount;

    @Column(name = "date_bs", nullable = false, length = 20, updatable = false)
    private String dateBs;

    @Column(length = 300, updatable = false)
    private String note;

    @Builder.Default
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt = Instant.now();

    public enum Kind { RECEIVED, CORRECTION, AGREED, REFUNDED }
}
