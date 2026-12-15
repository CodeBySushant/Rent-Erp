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

    /** Batch 38: tasks are per kind (a meter can have a move-in task and a closing task). */
    Optional<ReadingTask> findFirstByMeterIdAndKindAndStatusIn(UUID meterId, ReadingTask.Kind kind,
                                                               Collection<Status> statuses);

    /** Batch 38 (MR-008): the closing task of a meter for one vacate date. */
    Optional<ReadingTask> findFirstByMeterIdAndKindAndMoveInBsAndStatusIn(UUID meterId, ReadingTask.Kind kind,
                                                                         String moveInBs,
                                                                         Collection<Status> statuses);

    List<ReadingTask> findByPropertyIdAndKindAndMoveInBsAndStatusIn(UUID propertyId, ReadingTask.Kind kind,
                                                                    String moveInBs, Collection<Status> statuses);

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
