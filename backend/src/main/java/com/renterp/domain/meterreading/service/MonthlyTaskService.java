package com.renterp.domain.meterreading.service;

import com.renterp.common.util.BsCalendar;
import com.renterp.domain.meter.entity.Meter;
import com.renterp.domain.meter.entity.Meter.MeterStatus;
import com.renterp.domain.meter.entity.Meter.MeterType;
import com.renterp.domain.meter.repository.MeterRepository;
import com.renterp.domain.meterreading.entity.MeterReading;
import com.renterp.domain.meterreading.entity.MeterReading.ReadingStatus;
import com.renterp.domain.meterreading.entity.MeterReading.ReadingType;
import com.renterp.domain.meterreading.entity.ReadingTask;
import com.renterp.domain.meterreading.entity.ReadingTask.Status;
import com.renterp.domain.meterreading.repository.MeterReadingRepository;
import com.renterp.domain.meterreading.repository.MeterReadingSkipRepository;
import com.renterp.domain.meterreading.repository.ReadingTaskRepository;
import com.renterp.domain.property.entity.Property;
import com.renterp.domain.property.repository.PropertyRepository;
import jakarta.persistence.EntityManager;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Batch 40: the monthly reading as a task (the flow map's reading task life).
 *
 * <p>When a property's bill cycle opens (CR-53, {@code cycleOpenDays} before
 * the bill date) every active tenant sub-meter that has its first reading gets
 * one MONTHLY task for that bill date, an empty meter too (CR-35). The task
 * follows the meter's monthly reading:
 * <ul>
 *   <li>OPEN: nothing sent yet;</li>
 *   <li>LOCKED: a reading is waiting for the owner (the first one sent locks
 *       it; Approve or Reject only, CR-42);</li>
 *   <li>DONE: the reading was approved or entered by the owner;</li>
 *   <li>SKIPPED: the owner skipped the month (never a Path C closing, CR-60);
 *       its units roll into the next reading.</li>
 * </ul>
 * A rejected reading opens it again. A monthly task never expires: billing
 * shows "reading pending" until it is done. The readings themselves stay where
 * they were (the monthly reading screens); the task records where each meter
 * stands so every reading in the app moves through the same states.
 */
@Service
public class MonthlyTaskService {

    private static final Logger log = LogManager.getLogger(MonthlyTaskService.class);

    /** A monthly task does not expire on its own. */
    static final String NEVER = "9999-12-30";

    private final ReadingTaskRepository tasks;
    private final MeterRepository meters;
    private final MeterReadingRepository readings;
    private final MeterReadingSkipRepository skips;
    private final PropertyRepository properties;
    private final EntityManager em;

    public MonthlyTaskService(ReadingTaskRepository tasks, MeterRepository meters, MeterReadingRepository readings,
                              MeterReadingSkipRepository skips, PropertyRepository properties, EntityManager em) {
        this.tasks = tasks;
        this.meters = meters;
        this.readings = readings;
        this.skips = skips;
        this.properties = properties;
        this.em = em;
    }

    /**
     * Opens (once the cycle is open) and brings up to date the monthly tasks
     * of the property's current cycle. Returns the window used.
     */
    @Transactional
    public ReadingDueService.Window sync(UUID propertyId) {
        return sync(propertyId, BsCalendar.today());
    }

    ReadingDueService.Window sync(UUID propertyId, String today) {
        Property p = properties.findById(propertyId).orElse(null);
        if (p == null) {
            return null;
        }
        ReadingDueService.Window w = ReadingDueService.cycleOf(p, today);
        if (!w.isOpen()) {
            return w;
        }
        for (Meter meter : meters.findByPropertyIdAndMeterPurposeAndActiveTrue(propertyId,
                Meter.MeterPurpose.ELECTRICITY)) {
            if (meter.getMeterType() != MeterType.TENANT_SUPPLY || meter.getStatus() != MeterStatus.ACTIVE
                    || readings.findLatestConfirmed(meter.getId()).isEmpty()) {
                continue;
            }
            ReadingTask t = tasks.findFirstByMeterIdAndKindAndMoveInBs(meter.getId(), ReadingTask.Kind.MONTHLY,
                    w.close()).orElse(null);
            if (t == null) {
                t = tasks.saveAndFlush(ReadingTask.builder()
                        .propertyId(propertyId)
                        .meterId(meter.getId())
                        .kind(ReadingTask.Kind.MONTHLY)
                        .moveInBs(w.close())
                        .expiresOnBs(NEVER)
                        .build());
                log.info("Monthly reading task opened - meter: {}, bill date: {}", meter.getId(), w.close());
            }
            refresh(t, w);
        }
        return w;
    }

    /** Every morning: open the tasks of cycles that start today (CR-53). */
    @Scheduled(cron = "${app.readings.monthly-task-cron:0 10 7 * * *}", zone = "Asia/Kathmandu")
    @Transactional
    public void dailyJob() {
        for (Property p : em.createQuery("select p from Property p where p.active = true", Property.class)
                .getResultList()) {
            try {
                sync(p.getId());
            } catch (RuntimeException e) {
                log.warn("Monthly task sync failed - property: {}: {}", p.getId(), e.getMessage());
            }
        }
    }

    /** The meter's task state for the cycle, if its task exists. */
    public Optional<ReadingTask> taskOf(UUID meterId, String closeBs) {
        return tasks.findFirstByMeterIdAndKindAndMoveInBs(meterId, ReadingTask.Kind.MONTHLY, closeBs);
    }

    /** The task follows the meter's monthly reading and skip of its cycle. */
    void refresh(ReadingTask t, ReadingDueService.Window w) {
        Status before = t.getStatus();
        UUID readingBefore = t.getReadingId();
        Optional<MeterReading> r = monthlyReading(t.getMeterId(), w.openAfter(), w.close());
        if (r.isPresent()) {
            t.setReadingId(r.get().getId());
            t.setStatus(r.get().getStatus() == ReadingStatus.CONFIRMED ? Status.DONE : Status.LOCKED);
        } else if (skips.existsByMeterIdAndPeriodCloseBs(t.getMeterId(), w.close())) {
            t.setReadingId(null);
            t.setStatus(Status.SKIPPED);
        } else {
            t.setReadingId(null);
            t.setStatus(Status.OPEN);
        }
        boolean closed = t.getStatus() == Status.DONE || t.getStatus() == Status.SKIPPED;
        t.setClosedAt(closed ? (t.getClosedAt() != null ? t.getClosedAt() : Instant.now()) : null);
        if (before != t.getStatus() || !java.util.Objects.equals(readingBefore, t.getReadingId())) {
            tasks.save(t);
        }
    }

    private Optional<MeterReading> monthlyReading(UUID meterId, String openAfter, String close) {
        List<MeterReading> hits = em.createQuery("""
                select r from MeterReading r
                where r.meterId = :meter and r.readingType = :type and r.readingDateBs > :since
                  and r.readingDateBs <= :close and r.status in (:statuses)
                order by r.readingDateBs desc
                """, MeterReading.class)
                .setParameter("meter", meterId)
                .setParameter("type", ReadingType.BILLING_RUN)
                .setParameter("since", openAfter)
                .setParameter("close", close)
                .setParameter("statuses", List.of(ReadingStatus.PENDING, ReadingStatus.CONFIRMED))
                .setMaxResults(1)
                .getResultList();
        return hits.stream().findFirst();
    }
}
