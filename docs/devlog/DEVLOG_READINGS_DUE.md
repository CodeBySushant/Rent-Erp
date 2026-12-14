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
