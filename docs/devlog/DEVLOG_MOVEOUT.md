# Move-out (Phase 7) — Detailed Dev Log

**Table:** `move_outs` (V19)
**Status:** Implemented on `feature/app-integration`; live test `docs/api-tests/MoveOut/moveout_test.ps1`

## Endpoints

| Method | Path | Who | |
|---|---|---|---|
| POST | `/memberships/{id}/move-out` `{plannedMoveOutBs, reason?}` | the tenant or a manager | NOTICE_GIVEN |
| GET | `/memberships/{id}/move-out` | property viewers, the tenant | latest move-out (null if none) with a settlement preview while open |
| POST | `/move-outs/{id}/cancel` | the tenant or a manager | NOTICE_GIVEN → CANCELLED |
| POST | `/move-outs/{id}/settle` `{movedOutBs, finalCharges?, finalChargesNote?, deductions?, deductionsNote?}` | manager | NOTICE_GIVEN → SETTLED |
| GET | `/properties/{id}/move-outs?status=` | property viewers | list |

## Rules

* One open notice per tenancy (409 `MOVE_OUT_PENDING`, partial unique index). Date must be a real BS date, not in the past (400). Shorter than the property's notice period → `shortNotice` flag (allowed, shown).
* Settlement waits while a payment proof is pending (409 `PENDING_PAYMENTS`) and only runs once (409 `MOVE_OUT_CLOSED`, row lock). Ended tenancy → 400 `TENANCY_ENDED`.
* **Money, in one transaction:** the HELD deposit pays unpaid issued bills oldest first, each as an approved payment "Deposit applied at move-out" (`PaymentService.applyFromDeposit`: same lock and exactly-once rule as all payments); what is left covers final charges, then deductions; the rest is the refund. Deposit status → REFUNDED_FULL / REFUNDED_PARTIAL / APPLIED_TO_BALANCE. `tenantStillOwes` = bills the deposit did not cover + uncovered charges.
* **Tenancy:** ended through `MembershipService.terminate` on the move-out date, which closes room assignments — the rooms become vacant.
* **History:** bills are never deleted; uncovered bills stay owed; the move-out row keeps every number of the settlement.

## Not in this stage

The final bill for the last partial month is not generated automatically (the billing engine's departure top-up types are deferred); the owner enters it as "final charges" or runs the month's billing before settling.

## App

Owner tenant detail → Vacate: give notice, then settle (date, final charges, damages) or cancel; settled move-outs show the record. Tenant My Rooms → Move out: give or withdraw notice.

## Batch 38 (V45, 2026-12-15): move-out rebuild

Rebuilt to the flow map (RentEasy_Flow_Map, spec to CR-63). A billing cycle
is the BS month (Rentlo bills each month's rent on its own bill), so a cycle
end is the last day of a BS month.

**How a move-out starts**
* Tenant request (CR-22): `GET /memberships/{id}/move-out/options` gives the
  next 4 cycle ends and the notice period; `POST /memberships/{id}/move-out`
  with any date from today. The notice shortfall (`noticeShortfallDays`) is
  shown to the owner. `POST /move-outs/{id}/approve` (date never edited) or
  `/reject {reason?}` (REJECTED; the tenant may ask again).
* Force Vacate (CR-47): `POST /memberships/{id}/force-vacate {vacateBs, reason,
  replaceExisting}`. A past date is allowed. With a move-out already open the
  owner gets `VACATE_IN_PROGRESS` first; with `replaceExisting` the old one
  becomes REPLACED (its draft settlement bill and untouched closing tasks are
  dropped). One whose tenancy already ended cannot be replaced.
* Path (CR-22/27, CR-47), set on approval (Force Vacate: when given),
  `MoveOutRules.classify`: A = before the current cycle end (a past date too),
  C = one of the 4 listed cycle ends, B = any other later date.

**Vacate date.** A daily job (06:40) and every property move-out list end the
tenancy on the vacate date (`MembershipService.terminate`, rooms free) and
set VACATED. A monthly run first does the same for its property.

**Change of mind.** `POST /move-outs/{id}/cancel`: the tenant withdraws a
request still waiting, or asks the owner to cancel an approved one
(`cancelRequested`); the owner cancels (`/cancel`) or keeps it (`/keep`). Only
while the tenancy is on and the settlement bill is not sent; a draft bill is
dropped.

**Closing readings (CR-54, MR-008, CR-60).** Path A/B: one task per sub-meter
on the leaver's rooms opens `move_day_task_days` (default 2) days before the
vacate date (kind MOVE_OUT_CLOSING, `move_in_bs` = vacate date; the owner
sets it 0–15 in the app's Meter Settings, `PUT /properties/{id}` `moveDayTaskDays`). The leaver
sends it with a photo (owner approves/rejects) or the owner enters it; the
reading is a VACANCY reading. Two leavers on one meter and date share the
task. Untouched when the meter's next monthly reading opens, it expires.
Path C: no task; the monthly reading of the period the vacate date falls in
closes it and cannot be skipped (`CLOSES_PATH_C_MOVE_OUT`; the due list shows
`closesMoveOut`).

**Settlement event (CR-48).** `GET /move-outs/{id}/settlement`. Opens: Path A
on approval, B once the vacate month's monthly run is confirmed, C once the
tenancy ended. Each meter is closed with
`POST .../settlement/meters/{meterId} {mode, acknowledgeUncharged}`:
* READING: the closing reading cuts the meter; the leaver pays their equal
  share of each stretch (between confirmed readings) among the tenants present.
* ESTIMATE (CR-49): the leaver's average daily share over their last two billed
  months (else the last one) x the days since their last bill; refused with no
  billed month. Final.
* PROCEED_WITHOUT (MR-010): refused with `PROCEED_WARNING` ("Electricity since
  X (about N days) will not be charged") until confirmed.
A meter can be closed once the tenancy ended even before a Path B settlement
opens. Ad hoc charges: `POST/DELETE .../settlement/charges`.

**Settlement bill (CR-13, CR-17).** `POST .../settlement/generate {electricityRatePerUnit?}`
makes a draft `tenant_bills` row (`is_settlement`, no billing run; rate
defaults to the last monthly bill's sub-meter rate). Lines: rent for unbilled
days up to the vacate date, unused prepaid rent credited, electricity per
meter, ad hoc charges, every unpaid bill of the tenancy (preview), then the
unused advance as a credit. Rent credit beyond the bill goes to
`refundable_credit`. `/discard` drops the draft; `/confirm` sends it once:
the unpaid bills lock and move onto it (`CarryForwardService.carryInto(bill,
ALL_MONTHS)`, `SETTLEMENT_CHANGED` if a payment changed them since the draft)
and the move-out becomes SETTLED. A settlement bill is never corrected.
Refused while a payment proof waits or a monthly draft holds this tenant.

**Monthly runs.** A run whose reading window holds a leaver's vacate date is
refused (`LEAVER_METERS_OPEN`) until their meters are closed. The engine takes
the leaver's part off what the stayers pay (`ElectricityEngine.stayersUnits`):
READING units off; ESTIMATE off and the stayers capped at their day share;
PROCEED_WITHOUT the leaver's day share to nobody. No monthly bill is the
"final bill" any more (the advance goes on the settlement bill).

**Deposit refund (CR-15, CR-24, CR-28).** The deposit never pays bills (the
old `/settle` that did is gone). `GET/POST /memberships/{id}/deposit-refunds`
(owner starts: amount <= deposit held + unused advance + refundable credit,
method, optional proof; only after the settlement bill is sent; one pending).
The tenant `POST /deposit-refunds/{id}/approve|reject {reason?}`. Approved:
split advance, then credit, then deposit; the deposit part is a REFUNDED
deposit entry. Reminders after 1, 3, 7 days, then weekly (09:50).

**Former tenants (CR-21).** Ended tenancies stay in `/me/stay`; their bills,
payments, the settlement bill and refunds stay readable and payable.

Tests: `MoveOutRulesTest`, `MoveOutServiceTest`, `LeaverUnitsTest`,
`DepositRefundSplitTest`; batch 36/37 tests updated for the new task lookup
and the CR-60 query.

