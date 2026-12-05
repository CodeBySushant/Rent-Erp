# Notifications — Detailed Dev Log

**Tables:** `notifications`, `device_tokens` (V23)
**Endpoints (signed-in user, own data only):** `GET /api/v1/me/notifications?page&size` (newest first), `GET /api/v1/me/notifications/unread-count`, `POST /api/v1/me/notifications/{id}/read`, `POST /api/v1/me/notifications/read-all`, `POST /api/v1/me/devices {token, platform}`
**Status:** Implemented on `feature/app-integration`; live test `docs/api-tests/Notifications/notifications_test.ps1`

## What creates a notification

| Event (service) | Recipient | Type | Opens |
|---|---|---|---|
| Billing run sent (`BillingRunService.confirm`) | each tenant | BILL_ISSUED (month · amount · due date) | bill |
| Owner records a payment (`PaymentService.record`) | tenant | PAYMENT_RECORDED | bill |
| Tenant sends a proof (`submitProof`) | property staff | PAYMENT_PROOF_WAITING | bill |
| Owner approves / rejects a proof | tenant | PAYMENT_APPROVED / PAYMENT_REJECTED (with reason) | bill |
| Tenant submits a meter reading (`ReadingDueService.submitOwn`) | property staff | READING_SUBMITTED | meter |
| Request raised (`TenantRequestService.create`) | staff (by tenant) or tenant (by owner) | REQUEST_CREATED | request |
| Request approved / rejected / completed | tenant | REQUEST_DECIDED | request |
| Join request (`JoinRequestService.create`, incl. join by code) | property staff | JOIN_REQUESTED | join request |
| Join request accepted / rejected | tenant | JOIN_ACCEPTED / JOIN_REJECTED | membership / join request |
| Move-out notice (`MoveOutService.giveNotice`) | staff (by tenant) or tenant (by owner) | MOVE_OUT_NOTICE | move-out |
| Move-out settled | tenant | MOVE_OUT_SETTLED (refund, still owed) | move-out |
| Agreement added | tenant | AGREEMENT_ADDED (property name, entity `AGREEMENT` = membership id) | owner sets the tenancy's agreement (V30, DEVLOG_AGREEMENT) |
| Support replied | the ticket's author (owner or tenant) | SUPPORT_TICKET_RESOLVED (`T-xxxxxxxx · note`, entity `SUPPORT_TICKET`) | admin resolves a support ticket (V29, DEVLOG_SUPPORT) |

"Property staff" = active `property_access` users of the property (owner and managers). A tenant is reached through their linked account; unlinked tenants get nothing. The person who made the change is never notified of it.

## Rules

* Written with `Propagation.MANDATORY` inside the change's own transaction: if the change rolls back, so does the notification.
* Amounts use Nepali grouping with "Rs" (`NotificationService.rs`), never the rupee sign.
* `title` is English; the app shows a translated title by `type`. `body` holds the details (month, amount, names, reasons).
* `device_tokens` stores push tokens (ANDROID / IOS / WEB) for Firebase later; nothing is pushed yet.

## App

Bell on the owner and tenant home screens shows an unread badge (refreshed every minute). Notifications screen (live): newest first, unread marked, tap → marks read and opens the bill / request / join requests / readings / move-out; "Mark all as read". Titles in English, Hindi, Nepali.

## Preferences (V31)

Push is sent only when the user's matching Notification Setting toggle is on;
the in-app list always gets the notification. Mapping and API:
[DEVLOG_NOTIFICATION_PREFS.md](DEVLOG_NOTIFICATION_PREFS.md).

---

## [2026-12] Audience by side (V36) and reading reminders

`notifications.audience` OWNER / TENANT and `?side=` on the inbox endpoints;
new type `READING_DUE` from `ReadingReminderJob`. Full record:
[DEVLOG_APP_INTEGRATION.md](DEVLOG_APP_INTEGRATION.md) → "Testing on the server".
