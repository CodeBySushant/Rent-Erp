package com.renterp.domain.notification.entity;

import com.renterp.common.entity.BaseAuditEntity;
import jakarta.persistence.*;
import lombok.*;
import lombok.experimental.SuperBuilder;

import java.time.Instant;
import java.util.UUID;

/** One notification for one user (V23). */
@Entity
@Table(name = "notifications")
@Getter
@Setter
@SuperBuilder
@NoArgsConstructor
@AllArgsConstructor
public class Notification extends BaseAuditEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(columnDefinition = "uuid", updatable = false, nullable = false)
    private UUID id;

    @Column(name = "user_id", columnDefinition = "uuid", nullable = false, updatable = false)
    private UUID userId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 40, updatable = false)
    private Type type;

    @Column(nullable = false, length = 150, updatable = false)
    private String title;

    @Column(length = 500, updatable = false)
    private String body;

    @Column(name = "property_id", columnDefinition = "uuid", updatable = false)
    private UUID propertyId;

    @Column(name = "entity_type", length = 40, updatable = false)
    private String entityType;

    @Column(name = "entity_id", columnDefinition = "uuid", updatable = false)
    private UUID entityId;

    @Column(name = "read_at")
    private Instant readAt;

    /** V36: which side of the app shows it; null = both (about the account). */
    @Enumerated(EnumType.STRING)
    @Column(length = 10, updatable = false)
    private Audience audience;

    /** The side of the app a notification belongs to (V36). */
    public enum Audience {
        OWNER, TENANT;

        /** OWNER / TENANT (any case), else null = no filter. */
        public static Audience parse(String side) {
            if (side == null || side.isBlank()) {
                return null;
            }
            return switch (side.trim().toUpperCase(java.util.Locale.ROOT)) {
                case "OWNER" -> OWNER;
                case "TENANT" -> TENANT;
                default -> throw com.renterp.common.exception.ApiException.badRequest(
                        "INVALID_SIDE", "side must be OWNER or TENANT.");
            };
        }
    }

    /** What happened. The app shows a translated title per type. */
    public enum Type {
        BILL_ISSUED("Your bill is ready"),
        PAYMENT_RECORDED("Payment recorded"),
        PAYMENT_PROOF_WAITING("Payment waiting for approval"),
        PAYMENT_APPROVED("Payment approved"),
        PAYMENT_REJECTED("Payment rejected"),
        READING_SUBMITTED("Meter reading submitted"),
        READING_DUE("Meter reading due"),
        READING_REJECTED("Meter reading rejected"),
        REQUEST_CREATED("New request"),
        REQUEST_DECIDED("Request updated"),
        JOIN_REQUESTED("New join request"),
        JOIN_ACCEPTED("Join request accepted"),
        JOIN_REJECTED("Join request rejected"),
        MOVE_OUT_NOTICE("Move-out notice"),
        MOVE_OUT_APPROVED("Move-out approved"),
        MOVE_OUT_SETTLED("Move-out settled"),
        MOVE_OUT_REJECTED("Move-out request rejected"),
        MOVE_OUT_FORCED("Move-out set by your owner"),
        MOVE_OUT_CANCEL_REQUESTED("Tenant wants to stay"),
        MOVE_OUT_CANCELLED("Move-out cancelled"),
        DEPOSIT_REFUND_REQUESTED("Deposit refund to approve"),
        DEPOSIT_REFUND_APPROVED("Deposit refund approved"),
        DEPOSIT_REFUND_REJECTED("Deposit refund rejected"),
        ROOM_CHANGED("Your rooms changed"),
        SUPPORT_TICKET_RESOLVED("Support replied"),
        AGREEMENT_ADDED("Agreement added"),
        // Batch 41
        BILL_UNPAID("Bill not yet paid"),
        ADVANCE_CREDIT_SENT("Advance to approve"),
        ADVANCE_CREDIT_APPROVED("Advance approved"),
        ADVANCE_CREDIT_REJECTED("Advance rejected");

        public final String title;

        Type(String title) {
            this.title = title;
        }
    }
}
