package com.renterp.domain.tenancy.repository;

import com.renterp.domain.tenancy.entity.RoomChangeMeter;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

@Repository
public interface RoomChangeMeterRepository extends JpaRepository<RoomChangeMeter, UUID> {

    List<RoomChangeMeter> findByRoomChangeId(UUID roomChangeId);

    List<RoomChangeMeter> findByRoomChangeIdIn(Collection<UUID> roomChangeIds);

    List<RoomChangeMeter> findByTaskId(UUID taskId);

    boolean existsByTaskId(UUID taskId);
}
