package com.renterp.domain.notification.repository;

import com.renterp.domain.notification.entity.Notification;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.UUID;

@Repository
public interface NotificationRepository extends JpaRepository<Notification, UUID> {

    Page<Notification> findByUserIdOrderByCreatedAtDesc(UUID userId, Pageable pageable);

    long countByUserIdAndReadAtIsNull(UUID userId);

    @Modifying
    @Query("update Notification n set n.readAt = :now where n.userId = :userId and n.readAt is null")
    int markAllRead(@Param("userId") UUID userId, @Param("now") Instant now);

    // V36: one side of the app - its own notifications and the account-wide ones.

    @Query("select n from Notification n where n.userId = :userId and (n.audience = :side or n.audience is null)"
            + " order by n.createdAt desc")
    Page<Notification> findForSide(@Param("userId") UUID userId, @Param("side") Notification.Audience side,
                                   Pageable pageable);

    @Query("select count(n) from Notification n where n.userId = :userId and n.readAt is null"
            + " and (n.audience = :side or n.audience is null)")
    long countUnreadForSide(@Param("userId") UUID userId, @Param("side") Notification.Audience side);

    @Modifying
    @Query("update Notification n set n.readAt = :now where n.userId = :userId and n.readAt is null"
            + " and (n.audience = :side or n.audience is null)")
    int markAllReadForSide(@Param("userId") UUID userId, @Param("side") Notification.Audience side,
                           @Param("now") Instant now);
}
