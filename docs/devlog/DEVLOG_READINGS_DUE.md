# Readings due and tenant readings — Detailed Dev Log

**Endpoints:** `GET /api/v1/properties/{propertyId}/readings/due`, `GET /api/v1/me/meters`, `POST /api/v1/me/meters/{meterId}/readings`
**Status:** Implemented on `feature/app-integration`; live test `docs/api-tests/Readings/readings_test.ps1`

## What each returns

Per active meter: label, serial, type, purpose, responsibility, covered room names, last confirmed value and date, and this BS month's state — NONE / PENDING / CONFIRMED with the reading id, value, photo URL and whether a tenant submitted it. The tenant view adds `canSubmit` and, when false, the reason.

## Who may submit (tenant)

Active tenancy at the meter's property, the meter is TENANT_SUPPLY, and:

| Responsibility | Tenant may read when |
|---|---|
| LANDLORD_ONLY | never (403) |
| DESIGNATED_TENANT | they are `meters.designated_tenant_id` |
| FIRST_SUBMISSION_WINS | the meter currently covers one of their rooms |

The meter must already have a confirmed reading (the owner records the first, INITIAL, reading) → else 400 `NO_FIRST_READING`. One BILLING_RUN reading per meter per BS month: a second submission → 409 `READING_ALREADY_SUBMITTED` (first submission wins). The photo, if sent, must be the tenant's own upload with purpose METER_PHOTO (400 `PHOTO_INVALID`). The reading is created through `MeterReadingService.submitReading` (its value / rollover rules still apply), dated today (BS), PENDING, with `submitted_by` = the tenant; the owner confirms or discards it with the existing `/readings/{id}/confirm` and `DELETE /readings/{id}`.

## App

Owner Readings: every meter with Due / Waiting for confirmation / Done; record a new meter's first reading, enter the monthly reading (submit + confirm), or confirm / discard a tenant's reading with its photo. Tenant Reading Centre: their meters; submit the reading with a camera photo; owner-only / other-tenant / no-first-reading meters show why they cannot.


## Batch 36 (V43, 2026-12-14): Skip this month and "Update skipped meter reading"

From the flow map (CR-35, CR-51, CR-59, CR-62, MTR-079).

**Skip this month (owner).** `POST /api/v1/meters/{meterId}/skip-month` records a
`meter_reading_skips` row for the period closing now (`period_close_bs` = the bill
date); `DELETE` takes it back. Allowed only for a meter that has its first reading
and no reading (pending or confirmed) this period. Effects:
* `readings/due` and `me/meters` show `thisMonth = SKIPPED`; tenants cannot submit
  (`READING_SKIPPED`), and the bill-date reminder skips the meter.
* The bill's electricity line says "reading skipped this month" instead of
  "reading pending"; nothing is billed from the meter that month. The next
  reading's consumption is measured from the last confirmed reading, so it covers
  both months.
* Recording the month's reading after all removes the skip.
* Not yet: CR-60 (no Skip on a reading that closes a Path C settlement) waits for
  the move-out rebuild.

**Update skipped meter reading (CR-51).** When Add Tenant (or approving a join
request) starts a tenancy, every TENANT_SUPPLY meter on the newcomer's rooms is
checked: if its last monthly reading was skipped and no reading of any kind has
been confirmed since (CR-59), a `reading_tasks` row (`MOVE_IN_SKIPPED`) opens.
* Shown on the owner's and the tenant's Home (`GET /properties/{id}/reading-tasks`,
  `GET /me/reading-tasks`).
* `POST /reading-tasks/{id}/reading {readingValue, photoFileId}`: the newcomer
  sends it with a photo (task LOCKED, the owner approves or rejects:
  `/approve`, `/reject` — a rejection reopens it), or the owner enters it (DONE,
  no approval). The reading is a TENANT_JOIN reading dated today (not before the
  move-in date); billing already starts the newcomer's units from it.
* EXPIRED: untouched when the meter's next monthly reading opens (`expires_on_bs`,
  daily job at 09:20 and on every read). That month is then billed from the old
  reading (MTR-079 / CR-58). A LOCKED task never expires on its own.
* REPLACED: a second newcomer on the same meter while the first task is untouched
  (CR-62); one live task per meter (unique index). If the first reading was
  already sent, no second task opens: that reading serves both.
* The one-pending-reading-per-meter rule keeps the order lock (MTR-080).

Tests: `ReadingTaskServiceTest` (no task when read last cycle, task and its expiry,
a reading since the skip means no task, replace, a sent reading is not replaced,
other rooms, expiry job, expiry dates).

## Batch 37 (V44, 2026-12-15): Reject with a reason, and empty meters

**Reject a tenant's monthly reading.** `POST /api/v1/readings/{id}/reject {reason}`
(owner, required reason up to 300 characters) replaces deleting a tenant's
waiting reading without a word. Only a PENDING `BILLING_RUN` reading
(`NOT_A_MONTHLY_READING`, `READING_NOT_PENDING` otherwise).
* The reading still leaves the chain (the chain only holds PENDING and
  CONFIRMED rows), so the tenant can send a new one this period.
* `meter_reading_rejections` keeps the value, date, photo, who sent it, the
  reason and who rejected it, for the period (`period_close_bs`).
* The tenant gets a `READING_REJECTED` notification with the reason.
* `readings/due` and `me/meters` carry `rejectedReason` and `rejectedValue`
  while nothing waits for that meter this period, so the tenant's Reading
  Centre shows why and asks for a new reading.
* The owner's own unconfirmed entry can still be discarded (`DELETE /readings/{id}`).
* The skipped-meter task's `/reject` takes the same optional `{reason}`; it is
  kept on the task (`reading_tasks.reject_reason`, cleared when a new reading
  is sent) and returned as `rejectReason`.

**Empty meters.** A tenant-read meter that no current tenant can read: for a
shared meter none of its rooms has a tenant; for a designated meter its tenant
has left. LANDLORD_ONLY and main/infrastructure meters are never marked, since the
owner reads those anyway.
* `readings/due` marks it `vacant: true`; the app labels it "No tenant · you read it".
* On the day the reading window opens and on the bill date, the owner gets one
  `READING_DUE` notice for the empty meters still without a reading this period
  (not skipped, with a first reading).
* Their units are measured like any other month; billing already gives empty
  days to the owner.

Tests: `ReadingRejectTest` (reason kept, reading removed, tenant told; confirmed
and non-monthly readings refused; owner's own reading without a notice; empty
meter rules).


## Batch 40 (V47, 2026-12-15): bill cycle, monthly tasks, older reading first, draft runs

**Bill cycle (CR-53).** `properties.cycle_open_days`, set in Meter Settings (`PATCH /properties/{id}` `cycleOpenDays`, 0 = back to the default). Default 3 days before the bill date with sub-meters, 1 otherwise. The cycle opens readings, the "readings open" reminder, the opening of monthly tasks and one-off charges. `GET /properties/{id}/billing-cycle` → `{opensBs, closeBs, open, openDays, openDaysDefault}`. Skipped-meter and move-day tasks expire when the next cycle opens.

**One-off charges.** `POST /memberships/{id}/adjustments {adjustmentType, amount, reason}` is refused before the cycle opens (`CYCLE_NOT_OPEN`). `DELETE /adjustments/{id}` removes one that is not on a bill yet (VOID; `ADJUSTMENT_APPLIED` otherwise). The next bill run takes the pending ones as before.

**Monthly reading tasks.** `MonthlyTaskService` opens one `MONTHLY` task per active tenant sub-meter with a first reading, per bill date (`move_in_bs` = the bill date, no tenancy, never expires; empty meters included, CR-35). Opened by a daily job at 07:10 and whenever the due lists are read. State follows the meter's monthly reading of the cycle: OPEN (nothing), LOCKED (waiting for the owner), DONE (approved or owner-entered), SKIPPED (owner skipped), and OPEN again after a reject. `ReadingDueResponse.taskStatus` shows it (null before the cycle opens). Monthly tasks stay out of the Home task lists and the task endpoints refuse them (`MONTHLY_TASK`); the reading is sent and approved on the Readings screens as before.

**Older reading first (MTR-080).** Several readings may wait on one meter if they are of different kinds (a move-day reading and the monthly reading). A new one must fit the waiting ones: not lower than an earlier-dated one (`READING_BELOW_WAITING`), not higher than a later-dated one (`READING_ABOVE_LATER`); the same kind twice is still `READING_PENDING`. Approval goes oldest first: confirming a reading while an older one (earlier date, or same date sent earlier) waits is refused with `OLDER_READING_PENDING`; the due row's `olderPendingBs` names it.

**Draft runs (M05).** While a bill run for a later month is a draft, its bills already include the earlier bill's balance. The owner cannot record or approve a payment on that earlier bill until the run is sent or cancelled (409 `RUN_IN_DRAFT`). Tenants can still send a receipt; the owner approves it after.

Tests: `MonthlyTaskServiceTest`, `OlderReadingFirstTest`, `PaymentDraftRunTest`, `OneOffChargeCycleTest`, `ReadingWindowGateTest` (cycle days).
