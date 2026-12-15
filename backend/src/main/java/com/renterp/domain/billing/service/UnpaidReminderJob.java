package com.renterp.domain.billing.service;

import com.renterp.common.util.BsCalendar;
import com.renterp.domain.billing.entity.TenantBill;
import com.renterp.domain.notification.entity.Notification;
import com.renterp.domain.notification.service.NotificationService;
import com.renterp.domain.property.entity.Property;
import jakarta.persistence.EntityManager;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Batch 41 (CR-32): a property with no late fee has no due date, so its
 * tenants get gentle "not yet paid" reminders instead: 3 and 7 days after the
 * bill is sent, then every 7 days, until it is paid or carried onto the next
 * bill. Properties with a late fee keep the due date and the fee.
 */
@Component
public class UnpaidReminderJob {

    private static final Logger log = LogManager.getLogger(UnpaidReminderJob.class);

    private final EntityManager em;
    private final NotificationService notifier;

    public UnpaidReminderJob(EntityManager em, NotificationService notifier) {
        this.em = em;
        this.notifier = notifier;
    }

    @Scheduled(cron = "${app.billing.unpaid-reminder-cron:0 5 10 * * *}", zone = "Asia/Kathmandu")
    @Transactional(readOnly = true)
    public void run() {
        int n = remind(BsCalendar.today());
        if (n > 0) {
            log.info("Not-yet-paid reminders sent: {}", n);
        }
    }

    /** Sends today's reminders; returns how many. */
    @Transactional(readOnly = true)
    public int remind(String today) {
        List<TenantBill> unpaid = em.createQuery("""
                select b from TenantBill b
                where b.status = :issued and b.paymentStatus in (:open) and b.balanceDue > 0
                """, TenantBill.class)
                .setParameter("issued", TenantBill.Status.ISSUED)
                .setParameter("open", List.of(TenantBill.PaymentStatus.UNPAID, TenantBill.PaymentStatus.PARTIAL))
                .getResultList();
        Map<UUID, Boolean> noFee = new HashMap<>();
        int sent = 0;
        for (TenantBill b : unpaid) {
            boolean gentle = noFee.computeIfAbsent(b.getPropertyId(),
                    id -> noLateFee(em.find(Property.class, id)));
            if (!gentle || !dueToday(b.getGeneratedAtBs(), today)) {
                continue;
            }
            notifier.toTenant(b.getMembershipId(), Notification.Type.BILL_UNPAID,
                    (b.isSettlement() ? "Settlement bill" : b.getBillingMonthBs()) + " · still owed "
                            + NotificationService.rs(b.getBalanceDue()), "BILL", b.getId());
            sent++;
        }
        return sent;
    }

    /** No late fee set: the property has no due date (CR-32). */
    static boolean noLateFee(Property p) {
        if (p == null) {
            return false;
        }
        BigDecimal amount = p.getPenaltyAmount();
        return p.getPenaltyType() == null || p.getPenaltyType() == Property.PenaltyType.NONE
                || amount == null || amount.signum() <= 0;
    }

    /** 3 and 7 days after the bill was sent, then every 7 days. */
    static boolean dueToday(String sentBs, String today) {
        if (sentBs == null || today == null) {
            return false;
        }
        long d = BsCalendar.daysBetween(sentBs, today);
        return d == 3 || (d >= 7 && d % 7 == 0);
    }
}
