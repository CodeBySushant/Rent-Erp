package com.renterp.domain.meterreading.service;

import com.renterp.common.util.BsCalendar;
import com.renterp.domain.meter.entity.Meter;
import com.renterp.domain.meter.entity.Meter.MeterStatus;
import com.renterp.domain.meter.entity.Meter.MeterType;
import com.renterp.domain.meter.entity.Meter.ReadingResponsibility;
import com.renterp.domain.meter.entity.MeterRoomCoverage;
import com.renterp.domain.meter.repository.MeterRepository;
import com.renterp.domain.meter.repository.MeterRoomCoverageRepository;
import com.renterp.domain.meterreading.entity.MeterReading.ReadingStatus;
import com.renterp.domain.meterreading.entity.MeterReading.ReadingType;
import com.renterp.domain.meterreading.repository.MeterReadingRepository;
import com.renterp.domain.notification.entity.Notification;
import com.renterp.domain.notification.service.NotificationService;
import com.renterp.domain.property.entity.Property;
import com.renterp.domain.tenancy.entity.RoomAssignment;
import com.renterp.domain.tenancy.entity.TenantPropertyMembership;
import com.renterp.domain.tenancy.entity.TenantPropertyMembership.MembershipStatus;
import com.renterp.domain.tenancy.repository.RoomAssignmentRepository;
import com.renterp.domain.tenancy.repository.TenantPropertyMembershipRepository;
import jakarta.persistence.EntityManager;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Batch 30: reminds tenants to submit their meter reading - on the day the
 * reading window opens ({@value BsCalendar#READING_WINDOW_DAYS} days before the
 * bill date) and, to those who have not yet, on the bill date itself.
 */
@Slf4j
@Component
public class ReadingReminderJob {

    private final EntityManager em;
    private final MeterRepository meters;
    private final MeterRoomCoverageRepository coverage;
    private final MeterReadingRepository readings;
    private final TenantPropertyMembershipRepository memberships;
    private final RoomAssignmentRepository assignments;
    private final NotificationService notifier;
    private final com.renterp.domain.meterreading.repository.MeterReadingSkipRepository skips;

    public ReadingReminderJob(EntityManager em, MeterRepository meters, MeterRoomCoverageRepository coverage,
                              MeterReadingRepository readings, TenantPropertyMembershipRepository memberships,
                              RoomAssignmentRepository assignments, NotificationService notifier,
                              com.renterp.domain.meterreading.repository.MeterReadingSkipRepository skips) {
        this.skips = skips;
        this.em = em;
        this.meters = meters;
        this.coverage = coverage;
        this.readings = readings;
        this.memberships = memberships;
        this.assignments = assignments;
        this.notifier = notifier;
    }

    // The server is on from 6 AM to midnight, so this runs in the morning.
    @Scheduled(cron = "${app.readings.reminder-cron:0 30 9 * * *}", zone = "Asia/Kathmandu")
    @Transactional
    public void run() {
        int sent = remind(BsCalendar.today());
        log.info("Meter reading reminders sent: {}", sent);
    }

    /** Sends today's reminders; returns how many. */
    @Transactional
    public int remind(String today) {
        List<Property> props = em.createQuery("select p from Property p where p.active = true", Property.class)
                .getResultList();
        int sent = 0;
        for (Property p : props) {
            ReadingDueService.Window w = ReadingDueService.Window.of(today, p.getBillingDay());
            boolean opening = today.equals(w.opens());
            boolean lastDay = today.equals(w.close());
            if (!opening && !lastDay) {
                continue;
            }
            List<Meter> tenantMeters = meters
                    .findByPropertyIdAndMeterPurposeAndActiveTrue(p.getId(), Meter.MeterPurpose.ELECTRICITY).stream()
                    .filter(m -> m.getMeterType() == MeterType.TENANT_SUPPLY && m.getStatus() == MeterStatus.ACTIVE
                            && m.getReadingResponsibility() != ReadingResponsibility.LANDLORD_ONLY)
                    .toList();
            if (tenantMeters.isEmpty()) {
                continue;
            }
            String from = BsCalendar.addDays(w.openAfter(), 1);
            for (TenantPropertyMembership m : memberships.findByPropertyIdAndStatus(p.getId(), MembershipStatus.ACTIVE)) {
                Set<UUID> rooms = assignments.findByMembershipIdAndEffectiveToBsIsNull(m.getId()).stream()
                        .map(RoomAssignment::getRoomId).collect(Collectors.toSet());
                List<Meter> mine = tenantMeters.stream()
                        .filter(meter -> coverage.findActiveAsOf(meter.getId(), today).stream()
                                .map(MeterRoomCoverage::getRoomId).anyMatch(rooms::contains))
                        // Batch 36: no reminder for a meter the owner skipped this month.
                        .filter(meter -> !skips.existsByMeterIdAndPeriodCloseBs(meter.getId(), w.close()))
                        .filter(meter -> opening || !readings.existsByMeterIdAndReadingTypeAndStatusInAndReadingDateBsBetween(
                                meter.getId(), ReadingType.BILLING_RUN,
                                List.of(ReadingStatus.PENDING, ReadingStatus.CONFIRMED), from, w.close()))
                        .toList();
                if (mine.isEmpty()) {
                    continue;
                }
                String body = opening
                        ? "Submit your meter reading by " + w.close()
                        : "Today is the last day to submit your meter reading";
                notifier.toTenant(m.getId(), Notification.Type.READING_DUE, body, "METER", mine.get(0).getId());
                sent++;
            }
        }
        return sent;
    }
}
