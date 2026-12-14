package com.renterp.domain.meterreading.repository;

import com.renterp.domain.meterreading.entity.ReadingTask;
import com.renterp.domain.meterreading.entity.ReadingTask.Status;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import jakarta.persistence.LockModeType;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface ReadingTaskRepository extends JpaRepository<ReadingTask, UUID> {

    Optional<ReadingTask> findFirstByMeterIdAndStatusIn(UUID meterId, Collection<Status> statuses);

    List<ReadingTask> findByPropertyIdAndStatusInOrderByCreatedAtAsc(UUID propertyId, Collection<Status> statuses);

    List<ReadingTask> findByMembershipIdInAndStatusInOrderByCreatedAtAsc(Collection<UUID> membershipIds,
                                                                         Collection<Status> statuses);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select t from ReadingTask t where t.id = :id")
    Optional<ReadingTask> findByIdForUpdate(@Param("id") UUID id);

    /** OPEN tasks whose meter's next monthly reading has opened. */
    @Query("select t from ReadingTask t where t.status = com.renterp.domain.meterreading.entity.ReadingTask$Status.OPEN "
            + "and t.expiresOnBs <= :today")
    List<ReadingTask> findOpenDue(@Param("today") String today);
}
