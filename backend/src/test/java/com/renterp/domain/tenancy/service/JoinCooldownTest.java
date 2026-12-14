package com.renterp.domain.tenancy.service;

import com.renterp.domain.notification.service.NotificationService;
import com.renterp.domain.property.repository.PropertyRepository;
import com.renterp.domain.tenancy.entity.JoinRequest;
import com.renterp.domain.tenancy.entity.JoinRequest.JoinRequestStatus;
import com.renterp.domain.tenancy.repository.JoinRequestRepository;
import com.renterp.domain.tenancy.repository.TenantProfileRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Batch 36: waiting after a rejection before asking the same property again. */
class JoinCooldownTest {

    private final UUID profile = UUID.randomUUID();
    private final UUID property = UUID.randomUUID();
    private final Instant now = Instant.parse("2026-12-14T10:00:00Z");
    private JoinRequestRepository repo;
    private JoinRequestService service;

    @BeforeEach
    void setUp() {
        repo = mock(JoinRequestRepository.class);
        service = new JoinRequestService(repo, mock(TenantProfileRepository.class), mock(PropertyRepository.class),
                mock(BlockedTenantService.class), mock(MembershipService.class), mock(NotificationService.class),
                24, "30,120,480");
    }

    private JoinRequest decided(JoinRequestStatus status, Duration ago) {
        return JoinRequest.builder().id(UUID.randomUUID()).tenantProfileId(profile).propertyId(property)
                .status(status).respondedAt(now.minus(ago)).expiresAt(now).build();
    }

    private void history(JoinRequest... newestFirst) {
        when(repo.findByTenantProfileIdAndPropertyIdAndStatusInAndRespondedAtAfterOrderByRespondedAtDesc(
                eq(profile), eq(property), any(), any())).thenReturn(List.of(newestFirst));
    }

    @Test
    void noRejectionNoWait() {
        history();
        assertThat(service.cooldownLeft(profile, property, now)).isEmpty();
    }

    @Test
    void firstRejectionWaitsThirtyMinutes() {
        history(decided(JoinRequestStatus.REJECTED, Duration.ofMinutes(10)));
        assertThat(service.cooldownLeft(profile, property, now)).contains(Duration.ofMinutes(20));
    }

    @Test
    void secondRejectionWaitsTwoHoursAndThirdEightHours() {
        history(decided(JoinRequestStatus.REJECTED, Duration.ofMinutes(15)),
                decided(JoinRequestStatus.REJECTED, Duration.ofHours(5)));
        assertThat(service.cooldownLeft(profile, property, now)).contains(Duration.ofMinutes(105));
        history(decided(JoinRequestStatus.REJECTED, Duration.ofHours(1)),
                decided(JoinRequestStatus.REJECTED, Duration.ofHours(5)),
                decided(JoinRequestStatus.REJECTED, Duration.ofDays(2)),
                decided(JoinRequestStatus.REJECTED, Duration.ofDays(3)));
        assertThat(service.cooldownLeft(profile, property, now)).contains(Duration.ofHours(7));
    }

    @Test
    void theWaitEnds() {
        history(decided(JoinRequestStatus.REJECTED, Duration.ofMinutes(31)));
        assertThat(service.cooldownLeft(profile, property, now)).isEmpty();
    }

    @Test
    void anAcceptanceResetsTheCount() {
        history(decided(JoinRequestStatus.REJECTED, Duration.ofMinutes(10)),
                decided(JoinRequestStatus.ACCEPTED, Duration.ofDays(1)),
                decided(JoinRequestStatus.REJECTED, Duration.ofDays(2)),
                decided(JoinRequestStatus.REJECTED, Duration.ofDays(3)));
        // One rejection since the acceptance: the 30-minute step.
        assertThat(service.cooldownLeft(profile, property, now)).contains(Duration.ofMinutes(20));
    }

    @Test
    void waitIsWrittenShort() {
        assertThat(JoinRequestService.waitText(Duration.ofMinutes(105))).isEqualTo("1 h 45 min");
        assertThat(JoinRequestService.waitText(Duration.ofMinutes(25))).isEqualTo("25 min");
        assertThat(JoinRequestService.waitText(Duration.ofHours(8))).isEqualTo("8 h");
        assertThat(JoinRequestService.waitText(Duration.ofSeconds(5))).isEqualTo("1 min");
    }

    @Test
    void stepsComeFromSettings() {
        assertThat(JoinRequestService.parseSteps("15, 60")).containsExactly(15, 60);
        assertThat(JoinRequestService.parseSteps("x")).containsExactly(30, 120, 480);
    }
}
