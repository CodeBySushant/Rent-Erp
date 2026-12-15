package com.renterp.domain.tenancy.service;

import com.renterp.common.exception.ApiException;
import com.renterp.domain.tenancy.dto.RoomChangeRequest;
import com.renterp.domain.tenancy.dto.RoomChangeResponse;
import com.renterp.domain.tenancy.dto.RoomTransferRequest;
import com.renterp.domain.tenancy.dto.RoomTransferResponse;
import com.renterp.domain.tenancy.entity.RoomAssignment;
import com.renterp.domain.tenancy.repository.RoomAssignmentRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

/**
 * Room transfer: one room for another from a date. Since batch 39 it is a
 * room change with one room removed and one added (move-day readings, rent
 * by days, CR-45, CR-46, CR-54, CR-63). The given rent is the new room's;
 * the tenant's other rooms keep theirs.
 */
@Service
public class RoomTransferService {

    private final RoomAssignmentRepository assignments;
    private final RoomChangeService roomChanges;

    public RoomTransferService(RoomAssignmentRepository assignments, RoomChangeService roomChanges) {
        this.assignments = assignments;
        this.roomChanges = roomChanges;
    }

    @Transactional
    public RoomTransferResponse transfer(UUID membershipId, RoomTransferRequest req) {
        if (req.getFromRoomId().equals(req.getToRoomId())) {
            throw ApiException.badRequest("SAME_ROOM", "Choose a different room.");
        }
        BigDecimal total = BigDecimal.ZERO;
        BigDecimal fromRent = null;
        for (RoomAssignment a : assignments.findByMembershipIdAndEffectiveToBsIsNull(membershipId)) {
            BigDecimal rent = a.getMonthlyRent() == null ? BigDecimal.ZERO : a.getMonthlyRent();
            total = total.add(rent);
            if (a.getRoomId().equals(req.getFromRoomId())) {
                fromRent = rent;
            }
        }
        RoomChangeRequest change = new RoomChangeRequest();
        change.setRemoveRoomIds(List.of(req.getFromRoomId()));
        change.setAddRoomIds(List.of(req.getToRoomId()));
        change.setEffectiveDateBs(req.getEffectiveDateBs());
        if (req.getMonthlyRent() != null && fromRent != null) {
            change.setMonthlyRent(total.subtract(fromRent).add(req.getMonthlyRent()));
        }
        RoomChangeResponse r = roomChanges.change(membershipId, change);
        BigDecimal rent = req.getMonthlyRent() != null ? req.getMonthlyRent() : fromRent;
        return new RoomTransferResponse(membershipId, req.getFromRoomId(), req.getToRoomId(),
                req.getEffectiveDateBs(), r.endedAssignmentId(), r.newAssignmentId(), rent);
    }
}
