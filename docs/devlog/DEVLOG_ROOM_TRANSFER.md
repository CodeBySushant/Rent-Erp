# Room transfer — Detailed Dev Log

**Endpoint:** `POST /api/v1/memberships/{membershipId}/room-transfer` `{fromRoomId, toRoomId, effectiveDateBs, monthlyRent?}` (owner / manager)
**Status:** Implemented on `feature/app-integration`; live test `docs/api-tests/RoomTransfer/transfer_test.ps1`

## Rules

* One transaction: the tenant's open assignment of the from-room ends on the date and a new assignment of the to-room starts that day (through `MembershipService.assignRoom`, which re-checks property and vacancy). Rent defaults to the old room's rent.
* Both rooms are locked (`SELECT … FOR UPDATE`, in id order so two transfers cannot deadlock); V16's one-open-assignment-per-room index backs it up.
* Refusals (nothing changes): tenancy ended 400 `TENANCY_ENDED`; same room 400 `SAME_ROOM`; not in the from-room 400 `NOT_IN_ROOM`; date not after the current move-in 400 `INVALID_DATE`; room of another property 400 `ROOM_NOT_IN_PROPERTY`; removed room 400 `ROOM_INACTIVE`; taken room 409 `ROOM_OCCUPIED`; another owner 403.
* History: the old assignment is closed, not deleted; billing for days before the date uses the old room and rent.

## App

Owner tenant page → Add Rooms → the tenant's rooms: move one to a vacant room (date, rent) or add another vacant room.

## Batch 39 (V46, 2026-12-15): room change as in the flow map

**Change.** `POST /api/v1/memberships/{id}/room-changes` (owner) with
`removeRoomIds`, `addRoomIds`, `effectiveDateBs` (the first day in the new
rooms) and an optional `monthlyRent` (the new total; omitted keeps it, CR-46).
Rules: at least one room stays (else Move out), added rooms must be Available,
the date is after the current rooms started and not after an open move-out's
vacate date. Every current assignment closes on the date and the new set opens
on it with the total rent split over the rooms (kept rooms first), so history
is kept. `POST /room-transfer` is now a room change with one room out and one in.

**Rent.** Bills charge each room assignment's rent for its own days; an
assignment closed on the day another of the same tenancy starts ends the day
before. Days already on an issued bill get the difference as a pending
adjustment (CHARGE or CREDIT) on the next bill.

**Readings (CR-36, CR-45, CR-54, CR-63, MR-008).** Meters covering only the
old rooms (LEAVE) or only the new ones (JOIN) are listed on the room change; a
meter shared by both is not read. Each gets a `ROOM_CHANGE` reading task
`moveDayTaskDays` before the date (default 2), on the tenant's and owner's
Home. A live move-out closing task on the same meter and date is shared (one
unique index over both kinds). The tenant sends a photo (owner approves) or the
owner enters it. Undone when the meter's next monthly reading opens, the task
expires and the units are split by days.

**Electricity (CR-61).** `StretchAllocator`: every confirmed reading cuts a
sub-meter; each stretch's units are spread over the days someone lived in its
rooms (room assignments, any tenancy) and each day's share is split equally
among those there. So: equal when nobody changed; by days otherwise; empty days
get no units; a stretch nobody lived in is billed to nobody; a tenant counts
once a day however many rooms. A leaver's share is not billed on the monthly
bill (it was on their settlement bill, computed with the same rule); an
estimate caps the others at the stretch units minus it; Proceed without
reading leaves the leaver's share to nobody. A newcomer whose skipped-meter
task expired counts the whole stretch (CR-58). Checked against the flow map's
cases M1, R3 and R4 (`StretchAllocatorTest`).

`GET /memberships/{id}/room-changes` and `GET /room-changes/{id}` give the
room-change card (meters, task state, reading) to the owner and the tenant.

