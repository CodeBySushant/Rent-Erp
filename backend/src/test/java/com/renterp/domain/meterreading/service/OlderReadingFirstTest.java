package com.renterp.domain.meterreading.service;

import com.renterp.common.exception.InvalidOperationException;
import com.renterp.domain.meter.repository.MeterRepository;
import com.renterp.domain.meterreading.dto.SubmitReadingRequest;
import com.renterp.domain.meterreading.entity.MeterReading;
import com.renterp.domain.meterreading.entity.MeterReading.ReadingStatus;
import com.renterp.domain.meterreading.entity.MeterReading.ReadingType;
import com.renterp.domain.meterreading.repository.MeterReadingRepository;
import com.renterp.domain.meterreading.repository.MeterReadingSkipRepository;
import com.renterp.domain.property.repository.PropertyRepository;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Batch 40 (MTR-080): readings of one meter are approved oldest first. */
class OlderReadingFirstTest {

    private final MeterReadingRepository repo = mock(MeterReadingRepository.class);
    private final MeterReadingService service = new MeterReadingService(repo, mock(MeterRepository.class),
            mock(PropertyRepository.class), mock(MeterReadingSkipRepository.class));
    private final UUID meterId = UUID.randomUUID();

    private MeterReading pending(ReadingType type, String date, String value, Instant created) {
        MeterReading r = MeterReading.builder().meterId(meterId).readingType(type).readingDateBs(date)
                .readingValue(new BigDecimal(value)).status(ReadingStatus.PENDING).createdAt(created).build();
        r.setId(UUID.randomUUID());
        return r;
    }

    private SubmitReadingRequest request(ReadingType type, String date, String value) {
        SubmitReadingRequest r = new SubmitReadingRequest();
        r.setReadingType(type);
        r.setReadingDateBs(date);
        r.setReadingValue(new BigDecimal(value));
        return r;
    }

    @Test
    void theNewerReadingWaitsForTheOlderOne() {
        Instant t0 = Instant.parse("2026-12-01T00:00:00Z");
        MeterReading closing = pending(ReadingType.VACANCY, "2083-08-25", "110", t0);
        MeterReading monthly = pending(ReadingType.BILLING_RUN, "2083-09-01", "120", t0.plusSeconds(60));
        when(repo.findByMeterIdAndStatus(meterId, ReadingStatus.PENDING)).thenReturn(List.of(closing, monthly));

        assertThat(service.olderWaiting(monthly)).contains(closing);
        assertThat(service.olderWaiting(closing)).isEmpty();
    }

    @Test
    void sameDayTheOneSentFirstGoesFirst() {
        Instant t0 = Instant.parse("2026-12-01T00:00:00Z");
        MeterReading a = pending(ReadingType.VACANCY, "2083-09-01", "118", t0);
        MeterReading b = pending(ReadingType.BILLING_RUN, "2083-09-01", "120", t0.plusSeconds(5));
        when(repo.findByMeterIdAndStatus(meterId, ReadingStatus.PENDING)).thenReturn(List.of(a, b));
        assertThat(service.olderWaiting(b)).contains(a);
        assertThat(service.olderWaiting(a)).isEmpty();
    }

    @Test
    void aNewReadingMustFitTheWaitingOnes() {
        MeterReading waiting = pending(ReadingType.VACANCY, "2083-08-25", "110", Instant.now());
        assertThatThrownBy(() -> MeterReadingService.checkAgainstWaiting(
                request(ReadingType.VACANCY, "2083-08-26", "111"), waiting))
                .isInstanceOf(InvalidOperationException.class).hasMessageContaining("already waiting");
        assertThatThrownBy(() -> MeterReadingService.checkAgainstWaiting(
                request(ReadingType.BILLING_RUN, "2083-09-01", "105"), waiting))
                .isInstanceOf(InvalidOperationException.class).hasMessageContaining("lower");
        assertThatThrownBy(() -> MeterReadingService.checkAgainstWaiting(
                request(ReadingType.BILLING_RUN, "2083-08-20", "115"), waiting))
                .isInstanceOf(InvalidOperationException.class).hasMessageContaining("higher");
        assertThatCode(() -> MeterReadingService.checkAgainstWaiting(
                request(ReadingType.BILLING_RUN, "2083-09-01", "120"), waiting)).doesNotThrowAnyException();
    }
}
