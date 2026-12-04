package com.renterp.domain.notification;

import com.renterp.common.exception.ApiException;
import com.renterp.domain.auth.repository.UserRepository;
import com.renterp.domain.auth.security.AccessGuard;
import com.renterp.domain.auth.security.AuthUser;
import com.renterp.domain.notification.entity.Notification;
import com.renterp.domain.notification.entity.Notification.Audience;
import com.renterp.domain.notification.push.PushSender;
import com.renterp.domain.notification.repository.DeviceTokenRepository;
import com.renterp.domain.notification.repository.NotificationRepository;
import com.renterp.domain.notification.service.NotificationPreferenceService;
import com.renterp.domain.notification.service.NotificationService;
import com.renterp.domain.tenancy.entity.TenantProfile;
import com.renterp.domain.tenancy.repository.TenantProfileRepository;
import com.renterp.domain.tenancy.repository.TenantPropertyMembershipRepository;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** V36: each notification belongs to the owner side, the tenant side, or both. */
class NotificationAudienceTest {

    private final NotificationRepository notifications = mock(NotificationRepository.class);
    private final TenantProfileRepository profiles = mock(TenantProfileRepository.class);
    private final AccessGuard guard = mock(AccessGuard.class);
    private final UserRepository users = mock(UserRepository.class);
    private final NotificationPreferenceService preferences = mock(NotificationPreferenceService.class);
    private NotificationService service;

    private final UUID me = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        service = new NotificationService(notifications, mock(DeviceTokenRepository.class),
                mock(TenantPropertyMembershipRepository.class), profiles, guard, mock(EntityManager.class),
                users, mock(PushSender.class), preferences);
        when(guard.current()).thenReturn(Optional.empty());
        when(users.findById(any())).thenReturn(Optional.empty());
        when(preferences.pushAllowed(any(), any())).thenReturn(false);
        when(notifications.save(any())).thenAnswer(i -> i.getArgument(0));
    }

    @Test
    void parseAcceptsBothSidesAndNothing() {
        assertThat(Audience.parse("owner")).isEqualTo(Audience.OWNER);
        assertThat(Audience.parse("TENANT")).isEqualTo(Audience.TENANT);
        assertThat(Audience.parse(null)).isNull();
        assertThat(Audience.parse(" ")).isNull();
        assertThatThrownBy(() -> Audience.parse("ADMIN")).isInstanceOf(ApiException.class);
    }

    @Test
    void aNotificationToATenantIsOnTheTenantSide() {
        UUID profileId = UUID.randomUUID();
        TenantProfile p = TenantProfile.builder().userId(me).build();
        when(profiles.findById(profileId)).thenReturn(Optional.of(p));

        service.toProfile(profileId, UUID.randomUUID(), Notification.Type.BILL_ISSUED, "x", "BILL", UUID.randomUUID());

        ArgumentCaptor<Notification> saved = ArgumentCaptor.forClass(Notification.class);
        verify(notifications).save(saved.capture());
        assertThat(saved.getValue().getAudience()).isEqualTo(Audience.TENANT);
    }

    @Test
    void anAccountNotificationIsOnBothSides() {
        service.toUser(me, Notification.Type.SUPPORT_TICKET_RESOLVED, "x", "SUPPORT_TICKET", UUID.randomUUID());

        ArgumentCaptor<Notification> saved = ArgumentCaptor.forClass(Notification.class);
        verify(notifications).save(saved.capture());
        assertThat(saved.getValue().getAudience()).isNull();
    }

    @Test
    void theListAndCountFilterBySide() {
        when(guard.requireUser()).thenReturn(new AuthUser(me, UUID.randomUUID(), null));
        Page<Notification> empty = new PageImpl<>(List.of());
        when(notifications.findForSide(eq(me), eq(Audience.OWNER), any(Pageable.class))).thenReturn(empty);
        when(notifications.countUnreadForSide(me, Audience.TENANT)).thenReturn(3L);

        service.mine(0, 30, "OWNER");
        assertThat(service.unreadCount("TENANT")).isEqualTo(3L);

        verify(notifications).findForSide(eq(me), eq(Audience.OWNER), any(Pageable.class));
        verify(notifications, never()).findByUserIdOrderByCreatedAtDesc(any(), any());
    }

    @Test
    void noSideKeepsTheOldBehaviour() {
        when(guard.requireUser()).thenReturn(new AuthUser(me, UUID.randomUUID(), null));
        when(notifications.countByUserIdAndReadAtIsNull(me)).thenReturn(5L);
        assertThat(service.unreadCount(null)).isEqualTo(5L);
        verify(notifications, never()).countUnreadForSide(any(), any());
    }
}
