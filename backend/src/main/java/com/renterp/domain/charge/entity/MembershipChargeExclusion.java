package com.renterp.domain.charge.entity;

import jakarta.persistence.*;
import lombok.*;

import java.io.Serializable;
import java.time.Instant;
import java.util.UUID;

/** A charge the owner turned off for one tenant (V35). No row = the charge applies. */
@Entity
@Table(name = "membership_charge_exclusions")
@IdClass(MembershipChargeExclusion.Key.class)
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class MembershipChargeExclusion {

    @Id
    @Column(name = "membership_id", columnDefinition = "uuid", nullable = false)
    private UUID membershipId;

    @Id
    @Column(name = "charge_template_id", columnDefinition = "uuid", nullable = false)
    private UUID chargeTemplateId;

    @Column(name = "created_at", nullable = false, updatable = false)
    @Builder.Default
    private Instant createdAt = Instant.now();

    @Getter
    @Setter
    @NoArgsConstructor
    @AllArgsConstructor
    @EqualsAndHashCode
    public static class Key implements Serializable {
        private UUID membershipId;
        private UUID chargeTemplateId;
    }
}
