# Rent ERP — Backend

Rental management SaaS for Nepal. Landlord-primary design: the landlord enters meter readings once a month on one screen, and the system produces correct, itemised, auditable bills for every tenant.

BS (Bikram Sambat) calendar throughout. NPR only.

---

## Table of contents

1. [Tech stack](#tech-stack)
2. [Prerequisites](#prerequisites)
3. [First-time setup](#first-time-setup)
4. [Running the backend](#running-the-backend)
5. [Verifying it works](#verifying-it-works)
6. [Testing the API with Postman](#testing-the-api-with-postman)
7. [Resetting the database](#resetting-the-database)
8. [Project structure](#project-structure)
9. [API surface](#api-surface)
10. [Troubleshooting](#troubleshooting)

---

## Tech stack

| Layer | Choice |
|---|---|
| Language | Java 25 (LTS) |
| Framework | Spring Boot 4.1.0 |
| Build | Maven 3.9+ (no wrapper — Maven must be installed) |
| Database | PostgreSQL 13+ (developed against 17) |
| Migrations | Flyway (V1 → V31) |
| ORM | Hibernate / Spring Data JPA, `ddl-auto: validate` |
| Job queue | db-scheduler 15.0.0 (Postgres-backed, no Kafka) |
| Connection pool | HikariCP (max 20) |
| Logging | Log4j2 (Logback excluded) |
| Concurrency | Virtual threads enabled (Project Loom) |
| Config | `.env` via dotenv-java; real env vars take precedence |

**Architecture:** monolith, not microservices. Flyway owns the schema; Hibernate only validates that entities match it. If they drift, startup fails loudly.

---

## Prerequisites

Install these before anything else.

| Requirement | Version | Verify with |
|---|---|---|
| JDK | **25** (hard requirement) | `java -version` |
| Maven | 3.9+ | `mvn -v` |
| PostgreSQL | 13+ | `psql --version` |

### Important: Maven must run on JDK 25

`mvn -v` prints the JDK **Maven itself** is using, which comes from `JAVA_HOME` — not from your PATH. If you have multiple JDKs installed, `java -version` and `mvn -v` can disagree.

`pom.xml` sets `<java.version>25</java.version>`. If Maven is on anything older you get `invalid source release: 25`.

Fix it (Windows PowerShell):

```powershell
# Current session only
$env:JAVA_HOME = "C:\Program Files\Eclipse Adoptium\jdk-25.0.4.7-hotspot"

# Permanent (new terminals only)
[Environment]::SetEnvironmentVariable("JAVA_HOME", "C:\Program Files\Eclipse Adoptium\jdk-25.0.4.7-hotspot", "User")
```

Adjust the path to your actual JDK 25 folder. Confirm with `mvn -v` — it should report `Java version: 25.x`.

### PostgreSQL on PATH

If `psql` isn't recognised, its `bin` folder isn't on PATH:

```powershell
# Current session only
$env:Path += ";C:\Program Files\PostgreSQL\17\bin"

# Permanent (new terminals only)
[Environment]::SetEnvironmentVariable("Path", $env:Path + ";C:\Program Files\PostgreSQL\17\bin", "User")
```

Session-scoped changes do **not** carry into other already-open terminals.

---

## First-time setup

### 1. Create the database

```powershell
psql -U postgres -c "CREATE DATABASE renterp;"
```

Do not create any tables. Flyway builds the entire schema on first boot.

The migrations use `gen_random_uuid()`, which is built into PostgreSQL 13+. No `pgcrypto` extension needed.

To avoid retyping the password each command in a session:

```powershell
$env:PGPASSWORD = "your_postgres_password"
```

### 2. Create `backend/.env`

Copy `.env.example` to `.env` and fill it in. The file **must** be at `backend/.env` — dotenv resolves `./` relative to where you launch the app, so you must also run from inside `backend/`.

```dotenv
APP_ENV=local
SERVER_PORT=8080

DB_HOST=localhost
DB_PORT=5432
DB_NAME=renterp
DB_USERNAME=postgres
DB_PASSWORD=your_postgres_password

JWT_SECRET=local_dev_secret_at_least_thirty_two_chars_long

# Local development only (see .env.example for every option):
APP_LOG_LEVEL=DEBUG
RATE_LIMIT_ENABLED=false
OTP_DEV_FIXED_CODE=123456

# Email (Forgot Password codes, support tickets). Optional locally; without
# MAIL_HOST, reset codes are written to backend/logs/rent-erp.log.
MAIL_HOST=smtp.gmail.com
MAIL_PORT=587
MAIL_USERNAME=sender@gmail.com
MAIL_PASSWORD=sixteencharapppw
MAIL_FROM=Rentlo <sender@gmail.com>
MAIL_STARTTLS=true
MAIL_SSL=false
```

Notes:

- **No defaults exist.** `application.yml` uses `${VAR}` with no fallbacks, so a missing variable is a startup crash, not a warning.
- **Skip inline comments.** dotenv-java does not reliably strip a trailing `# comment` from a value.
- **No quotes** around values. Special characters like `@` and `.` are fine; avoid `#`.
- `DEV_SECURITY_USER` / `DEV_SECURITY_PASSWORD` are no longer used (hardening H17) — delete them from old `.env` files.
- Logging is production-safe by default (INFO, no SQL, no bind values). Raise it locally with `APP_LOG_LEVEL`, `SQL_LOG_LEVEL`, `SQL_BIND_LOG_LEVEL` (see `.env.example`).
- Request limits are on by default. Set `RATE_LIMIT_ENABLED=false` on a developer machine running the live scripts.
- `OTP_DEV_FIXED_CODE` (6 digits, `APP_ENV=local` only — startup fails anywhere else): every code that is **not** really emailed (phone codes, or any code while `MAIL_HOST` is empty) is this value. A code that goes out by email is always random.
- Email: with Gmail, `MAIL_PASSWORD` is a 16-character **app password** (Google Account → Security → App passwords, needs 2-Step Verification), written without spaces; `MAIL_FROM` must use the same address. A healthy start logs `Email configured — host: smtp.gmail.com`. Never commit the real values.
- Sparrow SMS, AWS, Khalti, eSewa and FCM keys in `.env.example` are **not read by any current code**. Omit them.
- Watch out for Notepad saving as `.env.txt`. Verify with `dir -Force .env*`.

### 3. Build

```powershell
cd backend
mvn clean install -DskipTests
```

First run downloads several hundred MB of dependencies.

---

## Running the backend

```powershell
cd backend
mvn spring-boot:run
```

Must be run from `backend/`, or `.env` won't be found.

A healthy start looks like:

```
Successfully applied 31 migrations to schema "public", now at version v31
112 mappings in 'requestMappingHandlerMapping'
Tomcat started on port 8080 (http)
Started RentErpApplication in 6.4 seconds
```

Leave this terminal running. Use a second terminal for everything else.

Alternatively, run the packaged jar:

```powershell
cd backend
java -jar target/rent-erp-backend-0.1.0-SNAPSHOT.jar
```

Logs are written to `backend/logs/rent-erp.log` and `backend/logs/rent-erp-sql.log` (SQL only, 7-day retention).

### Harmless startup messages

- `ΓÇö` instead of an em-dash — PowerShell rendering UTF-8 in cp437. Cosmetic.
- `HHH90000025: PostgreSQLDialect does not need to be specified explicitly` — `application.yml` sets a dialect Spring would auto-detect anyway.
- Lombok `sun.misc.Unsafe` deprecation warnings during compile.

---

## Verifying it works

### In a browser

| URL | Shows |
|---|---|
| `http://localhost:8080/actuator/health` | `{"status":"UP"}`; component details (db, disk) only with an ADMIN token |
| `http://localhost:8080/actuator/flyway` | All 31 migrations with checksums (ADMIN token) |
| `http://localhost:8080/actuator/metrics` | JVM memory, threads, request timings (ADMIN token) |
| `http://localhost:8080/api/v1/users` | Real endpoint — empty paginated list on a fresh DB |

Health should report `"status":"UP"` with `db` showing `result: 1`. That's the single best "is the backend fine?" check — if it's green, any API failure is application logic, not infrastructure.

There is **no root page** (`/` returns 404 JSON) and **no Swagger UI** (springdoc isn't a dependency). The Postman collections are the API documentation.

### From the command line

```powershell
Invoke-RestMethod -Uri http://localhost:8080/api/v1/users -Method Post -ContentType 'application/json' -Body '{"phone":"9800000001","name":"Test Owner","role":"LANDLORD"}'
```

Expect a 201 with a UUID, `createdAt`, `kycStatus: PENDING`.

> **PowerShell warning:** bare `curl` is an alias for `Invoke-WebRequest` and takes different flags. Use `curl.exe` for real curl — but note PowerShell mangles JSON in `-d` arguments. `Invoke-RestMethod` is the reliable option. Never use `--%` with a variable; it stops PowerShell parsing entirely, so `$body` is passed as a literal string.

---

## Testing the API with Postman

Ten collections live in `docs/api-tests/<Controller>/`, ~280 requests total.

### Import

Postman → **Import** → **Folders** → select `docs/api-tests` → Import. All ten load at once. (Or **Files**, multi-selecting the ten `.postman_collection.json` files.)

### Run order

Each collection seeds its own fixtures, but concepts build up. Run top to bottom.

| # | Collection | Requests | Auto-chains IDs |
|---|---|---|---|
| 1 | UserController | 10 | Yes |
| 2 | PropertyController | 12 | Yes |
| 3 | PropertyAccessController | 18 | Yes |
| 4 | StructureController | 30 | Yes |
| 5 | ChargeController | 25 | Yes |
| 6 | MeterController | 39 | Yes |
| 7 | MeterReadingController | 46 | Yes |
| 8 | TenancyController | 42 | Yes |
| 9 | TenantFinanceController | 33 | Yes |
| 10 | BillingController | 25 | **No** |

Collections 1–9 have test scripts on every request that capture IDs (`propertyId`, `floorId`, `roomId`, …) into collection variables. Select a collection → **Run** → 1 iteration → **Run**. Everything self-wires.

Each folder also contains:

- `TEST_RESULTS.md` — expected status code and outcome per scenario
- `responses/` — previously recorded response bodies, for diffing failures

### Two gotchas

**BillingController uses a different `baseUrl`.** It is `http://localhost:8080/api/v1`, while the other nine are `http://localhost:8080` with `/api/v1` inside each request path. Keep these as per-collection variables — one shared environment variable will 404 half your requests.

**BillingController has no test scripts,** so `propertyId`, `membershipId`, `tariffId`, `runId`, and `billId` are not populated automatically. Use the bundled script instead (Git Bash or WSL):

```bash
cd docs/api-tests/BillingController
bash billing_test.sh
```

It builds its own fixtures using run-unique phone numbers (safely re-runnable) and prints PASS/FAIL across 35 scenarios. It echoes the IDs it creates, which you can paste into the Postman collection variables to explore individual endpoints afterwards.

There is also `billing_pass2_test.sh` for the metered/corrections/async scenarios.

### Unit tests

```powershell
cd backend
mvn test
```

221 tests on `feature/app-integration` and 225 on `temp/signup-no-otp` (2026-12-05; the temp branch adds `AuthServiceRegisterTest`). Among them: `BsCalendarTest` (BS month lengths, parsing, day arithmetic, today in Nepal time), `BillingPass2MathTest`, `JwtServiceTest`, `TokenHasherTest`, `PasswordPolicyTest`, `AccessGuardTest`, `FileTypeSnifferTest`, `LocalFileStorageTest`, `JoinCodeGeneratorTest`, `OtpServiceDeliveryTest`, `OtpServiceFixedCodeTest`, `PasswordResetServiceTest`, `SupportTicketServiceTest`, `RoomServiceDeleteTest` and the application context test (needs PostgreSQL and a working `backend/.env`).

### Live API scripts (branch `feature/app-integration`)

PowerShell scripts that register their own users and data on a running backend (`APP_ENV=local`, so OTP codes are read from `backend/logs/rent-erp.log`). Each waits up to 90 s for `/actuator/health`. Stop any older backend on port 8080 first, or it answers instead of the new build:

```powershell
Get-NetTCPConnection -LocalPort 8080 -State Listen -ErrorAction SilentlyContinue | ForEach-Object { Stop-Process -Id $_.OwningProcess -Force }
powershell -ExecutionPolicy Bypass -File docs\api-tests\<Area>\<script>.ps1
```

| Area | Script | Last run |
|---|---|---|
| Auth | `AuthController/auth_test.ps1` | 46/46 |
| Authorization | `Authorization/authz_test.ps1` | 59/59 |
| Files | `FileController/files_test.ps1` | 28/28 |
| Dashboard | `DashboardController/dashboard_test.ps1` | 27/27 |
| Add Tenant | `TenantOnboarding/add_tenant_test.ps1` | 22/22 |
| Join by code | `JoinByCode/join_test.ps1` | 22/22 |
| My Stay | `MyStay/mystay_test.ps1` | 20/20 |
| Billing flow | `BillingFlow/billing_flow_test.ps1` | 21/21 |
| Payments | `PaymentController/payments_test.ps1` | 39/39 |
| Readings due | `Readings/readings_test.ps1` | 21/21 |
| Move-out | `MoveOut/moveout_test.ps1` | 29/29 |
| Room transfer | `RoomTransfer/transfer_test.ps1` | 16/16 |
| Requests | `Requests/requests_test.ps1` | 26/26 |
| Payment details | `PaymentDetails/payment_details_test.ps1` | 14/14 |
| Account | `Account/account_test.ps1` | 38/38 |
| Notifications | `Notifications/notifications_test.ps1` | 23/23 |

---

## Resetting the database

Postman runs leave data behind, and `phone` is `UNIQUE`. If a collection cascades into 409s, reset:

```powershell
# 1. Stop the app first — Ctrl+C in the spring-boot:run terminal.
#    Postgres refuses DROP DATABASE while Hikari holds connections.

psql -U postgres -c "DROP DATABASE renterp;"
psql -U postgres -c "CREATE DATABASE renterp;"

# 2. Restart
cd backend
mvn spring-boot:run
```

Flyway rebuilds all 31 migrations in under a second. Whole cycle takes under a minute.

If connections persist after stopping the app:

```powershell
psql -U postgres -c "DROP DATABASE renterp WITH (FORCE);"
```

---

## Project structure

```
Rent-Erp/
├── backend/
│   ├── pom.xml
│   ├── .env                      ← you create this (gitignored)
│   ├── .env.example
│   ├── logs/                     ← generated at runtime
│   └── src/main/
│       ├── java/com/renterp/
│       │   ├── RentErpApplication.java
│       │   ├── config/           SecurityConfig, JpaAuditingConfig
│       │   ├── common/           BsCalendar, ApiResponse, exceptions
│       │   └── domain/           one package per bounded context
│       │       ├── auth/         users, sessions, OTP attempts
│       │       ├── property/     properties + policy settings
│       │       ├── propertyaccess/  owner / manager / view-only grants
│       │       ├── structure/    floors, rooms
│       │       ├── charge/       charge templates
│       │       ├── meter/        meters, coverage, infra scope
│       │       ├── meterreading/ readings, corrections, replacements
│       │       ├── tenancy/      profiles, KYC, join requests, memberships
│       │       ├── tenantfinance/ deposits, advance rent, rent increments
│       │       ├── billing/      tariffs, billing runs, bills, corrections
│       │       ├── file/         uploads (type from bytes, size cap, access rules)
│       │       ├── dashboard/    dashboard, property summary, tenant rows
│       │       ├── payment/      payments, proofs, approval
│       │       ├── moveout/      move-out notice and settlement
│       │       ├── request/      tenant requests
│       │       └── notification/ in-app notifications, device tokens
│       └── resources/
│           ├── application.yml
│           ├── log4j2.xml
│           └── db/migration/     V1 → V31
├── scripts/
│   └── update_branch_log.ps1     regenerates docs/BRANCH_COMMITS.md
└── docs/
    ├── api-tests/<Area>/         Postman collections or live PowerShell scripts + TEST_RESULTS.md
    ├── devlog/                   per-domain development notes
    ├── BRANCH_COMMITS.md         commits on the current branch (generated)
    ├── PR_APP_INTEGRATION.md     pull-request draft for feature/app-integration
    └── CONTROLLER_TABLE_MAP.md
```

Each domain package follows the same layout: `entity/` → `repository/` → `service/` → `controller/`, with `dto/` for request and response shapes.

---

## API surface

All routes are under `/api/v1`. **On `feature/app-integration`, every route needs `Authorization: Bearer <accessToken>`** except `/api/v1/auth/*` (sign-up, login, refresh) and `/actuator/health`. Get a token from `/api/v1/auth/register`, `/auth/login` or `/auth/login/password`; see [docs/devlog/DEVLOG_AUTH.md](docs/devlog/DEVLOG_AUTH.md). For local runs of the older Postman collections, set `AUTH_ENFORCED=false` in `backend/.env`. With `APP_ENV=local`, OTP codes are written to `backend/logs/rent-erp.log`.

> **Branch `temp/signup-no-otp`:** no phone OTP at all (no SMS provider yet). Email + password only: `/auth/register` (no code), `/auth/login/password`, and Forgot Password by email. `/auth/otp/*`, `/auth/login` and the `/me/phone*` and `/me/email*` change endpoints do not exist here. See [docs/devlog/DEVLOG_SIGNUP_NO_OTP.md](docs/devlog/DEVLOG_SIGNUP_NO_OTP.md).

| Base path | Controller |
|---|---|
| `/auth` | AuthController (sign-up, login, refresh, logout, me) |
| `/users` | UserController |
| `/properties` | PropertyController |
| `/property-access` | PropertyAccessController |
| `/floors`, `/rooms` | FloorController, RoomController |
| `/charge-templates` | ChargeTemplateController |
| `/meters` | MeterController (+ coverage, infra-scope sub-resources) |
| `/meters/{id}/readings`, `/readings` | MeterReadingController |
| `/coverage-events` | CoverageEventController |
| `/tenant-profiles` | TenantProfileController (+ KYC sub-resources) |
| `/join-requests` | JoinRequestController |
| `/memberships` | MembershipController (+ room assignments) |
| `/properties/{id}/blocked-tenants` | BlockedTenantController |
| `/memberships/{id}/deposit`, `/advance-rent`, `/opening-balance` | TenantFinanceController |
| `/tariffs` | TariffController |
| `/properties/{id}/billing-runs`, `/billing-runs` | BillingRunController |
| `/tenant-bills`, `/memberships/{id}/bills` | TenantBillController |
| `/auth` | AuthController (branch `feature/app-integration`) |
| `/files` | FileController (branch `feature/app-integration`) |
| `/dashboard`, `/properties/{id}/summary`, `/properties/{id}/tenants` | DashboardController (branch `feature/app-integration`) |
| `POST /properties/{id}/tenants` | TenantOnboardingController — Add Tenant (branch `feature/app-integration`) |
| `/join/{code}` | JoinByCodeController (branch `feature/app-integration`) |
| `/me/stay` | MyStayController (branch `feature/app-integration`) |
| `/tenant-bills/{id}/payments`, `/payment-proofs`, `/payments/{id}/…`, `/me/payments` | PaymentController (branch `feature/app-integration`) |
| `/properties/{id}/readings/due`, `/me/meters` | ReadingDueController (branch `feature/app-integration`) |
| `/memberships/{id}/move-out`, `/move-outs/{id}/…` | MoveOutController (branch `feature/app-integration`) |
| `/memberships/{id}/room-transfer` | RoomTransferController (branch `feature/app-integration`) |
| `/memberships/{id}/requests`, `/requests/{id}/…`, `/me/requests` | TenantRequestController (branch `feature/app-integration`) |
| `/properties/{id}/payment-details` | PaymentDetailsController (branch `feature/app-integration`) |
| `/me/password`, `/me/phone`, `/me/email`, `/me/sessions`, `DELETE /me` | AccountController (branch `feature/app-integration`) |
| `/me/notifications…`, `/me/devices` | NotificationController (branch `feature/app-integration`) |

### Response envelope

Every response is wrapped:

```json
{
  "success": true,
  "data": { },
  "timestamp": "2026-08-10T15:36:54.452Z"
}
```

### Error status codes

| Status | Thrown by |
|---|---|
| 400 | `InvalidOperationException` (business rule) or bean validation failure |
| 404 | `ResourceNotFoundException` |
| 409 | `DuplicateResourceException` |
| 500 | Anything unmapped — check the log for `Unhandled exception:` |

A 500 with `"An unexpected error occurred"` usually means a malformed request body reached the controller, since `HttpMessageNotReadableException` isn't specifically handled.

### Domain conventions

- **All primary keys are UUIDs** (`gen_random_uuid()`), never sequential
- **All timestamps are `TIMESTAMPTZ`** stored in UTC; Nepal time (UTC+05:45) is a display concern
- **BS dates are `VARCHAR`** in `"2082-04-15"` form — never a Postgres `DATE`
- **Money is `NUMERIC(10,2)`**, never float; blended rates are `NUMERIC(10,4)`
- **Soft deletes only** — records carry `is_active`, nothing is hard-deleted
- **BS months run 29–32 days.** Never assume 30. `BsCalendar` covers 1970–2090 and fails loudly outside that range.
- Phone numbers must match `^(97|98)\d{8}$` (Nepal mobile)

---

## Troubleshooting

| Symptom | Cause and fix |
|---|---|
| `Could not resolve placeholder 'DB_HOST'` | `.env` not found. Run from `backend/`, and check the file isn't named `.env.txt`. |
| `invalid source release: 25` | Maven is on an older JDK. Set `JAVA_HOME` to JDK 25 and confirm with `mvn -v`. |
| `Schema-validation: missing table [x]` | Flyway didn't run. Confirm `renterp` exists and credentials are right. |
| `relation "scheduled_tasks" does not exist` | V2 migration didn't apply — check `/actuator/flyway`. |
| `password authentication failed for user "postgres"` | Wrong password. Set `$env:PGPASSWORD` to avoid retyping. |
| `database "renterp" is being accessed by other users` | The app still holds connections. Ctrl+C it first, or use `WITH (FORCE)`. |
| `psql: term not recognized` | PATH not set in *this* terminal — session changes don't propagate to open windows. |
| `Port 8080 already in use` | An earlier instance is still running: `netstat -ano \| findstr :8080`, then `taskkill /PID <pid> /F`. |
| 500 on a POST from PowerShell | PowerShell mangled the JSON body. Use `Invoke-RestMethod`, or just use Postman. |
| 409 during a Postman run | Leftover data from a previous run — `phone` is UNIQUE. Reset the database. |
| `curl: URL rejected: Port number was not a decimal number` | PowerShell split the command. Not a curl problem — switch to `Invoke-RestMethod`. |

### Reading errors

The catch-all handler logs a full stack trace even though the client only sees a generic message. To find it:

```powershell
Select-String -Path backend\logs\rent-erp.log -Pattern "Unhandled exception" -Context 0,15
```

SQL statements and bind parameters go to `backend/logs/rent-erp-sql.log` — useful when a constraint violation isn't obvious from the API response.

---

## Current state

**Testing on the server (2026-12-05 to 12-15, V32–V49):** while a full billing month was tested from the app on the server, the following were added or fixed. Details per batch: [docs/devlog/DEVLOG_APP_INTEGRATION.md](docs/devlog/DEVLOG_APP_INTEGRATION.md) → "Testing on the server".

* **V32–V35 (2026-11-30):** total members per tenancy; agreed deposit and advance; advance rent kept for the last month and used on the final bill; charges the owner turns off for one tenant (a SHARED charge is split only between the tenants it applies to).
* **V36 — notifications by side:** `notifications.audience` (OWNER / TENANT, backfilled); `GET /me/notifications`, `/unread-count` and `POST /read-all` take `?side=`. Sub-metered bills show one electricity line per meter (units × rate).
* **V37 — deposit history:** `tenant_deposit_entries`; `GET /memberships/{id}/deposit-ledger`, `POST …/deposit-payments`, `POST …/deposit-correction` (reason required), `PUT …/deposit-agreed`; never above the agreed amount (`DEPOSIT_MORE_THAN_AGREED`), only while the deposit is held.
* **Water billed once:** a property's saved "Water Charge" is its fixed water amount (counted as water on the bill); `waterFixedAmount` in Create Bill is only used when there is no such charge.
* **V38 — meter readings before the bill date:** a bill takes the confirmed readings dated after the previous run's cut-off up to its bill date (the billing day of the next month) or the day it is made, if earlier; each run stores `electricity_from_bs` / `electricity_to_bs`, so no reading is skipped or billed twice. Tenants may submit only in the 5 days before the bill date (`READING_WINDOW_CLOSED` otherwise); one reading per reading period; `ReadingDueResponse` has `windowOpensBs` / `windowClosesBs`. `ReadingReminderJob` (9:30 AM Nepal time) sends `READING_DUE` when the window opens and, to tenants who have not submitted, on the bill date.
* **V39 — receipts sent again:** `payments.replaces_payment_id` links a receipt sent after a rejection to the rejected one (once); payment responses carry `replacedByPaymentId`, `previousRejectionReason`, the receipt's type and name, the bill month and the tenant's name.
* **V40 — carry forward:** when a month's bill is sent, each older bill that still owes money is closed as `CARRIED_FORWARD` (charges and payments kept, balance 0, `carried_to_bill_id`, `carried_out_amount`) and its balance is added to the new bill as "Previous balance (month)" (`carried_in_amount`, a line with `sourceBillId` / `sourceMonthBs`). One `bill_carry_forwards` row per move (one ACTIVE per older bill); cancelling the newer run reverses them. Run totals and "billed" count new charges only. A carried bill takes no new payments (`BILL_CARRIED_FORWARD`); a receipt sent before the carry is applied to the newer bill on approval (`payments.applied_bill_id`). Late fees only on a bill's own unpaid charges. Details: [docs/devlog/DEVLOG_BILLING.md](docs/devlog/DEVLOG_BILLING.md) → "Carry forward".
* **V41 — property photo and identity re-verification:** `properties.image_file_id`; uploads with purpose `PROPERTY_IMAGE` (PNG, JPG or WebP, at most 2 MB, checked from the bytes) are set with `PUT /properties/{id}/image {fileId}` and removed with `DELETE` (owner / manager; the old photo is discarded); `PropertyResponse.imageUrl`. Owner identity gets review columns (`review_status`, `reviewed_at/by`, `review_note`) and `identity_reverification_requests` (PENDING → APPROVED / REJECTED → COMPLETED, one open request per user, replaced files kept). `POST /me/identity/reverification`; a stored owner identity can be replaced only after an approved request (`IDENTITY_ALREADY_SUBMITTED`, `REVERIFICATION_PENDING`); `IdentityResponse` has `reverification` and `canUpdate`. Admin API (no screen yet): `GET /admin/identity-reverifications`, `POST …/{id}/approve | reject`.
* **V43 — skip a month's reading, skipped-meter task, join cooldown:** the owner can skip a meter's monthly reading (`POST`/`DELETE /meters/{id}/skip-month`); the due list shows `SKIPPED`, tenants cannot submit it, no reminder is sent, the bill line says "reading skipped this month" and the next reading's units cover both months. A tenant who moves in onto a meter skipped last month gets an "Update skipped meter reading" task (`reading_tasks`; `/properties/{id}/reading-tasks`, `/me/reading-tasks`, `/reading-tasks/{id}/reading|approve|reject`): tenant photo (owner approves) or owner entry; untouched it expires when the next monthly reading opens; a second newcomer replaces an untouched task. After a rejection a tenant waits before asking the same property again: 30 min, 2 h, then 8 h (`JOIN_COOLDOWN`, setting `app.tenancy.join-reject-cooldown-minutes`). Details: [docs/devlog/DEVLOG_READINGS_DUE.md](docs/devlog/DEVLOG_READINGS_DUE.md), [docs/devlog/DEVLOG_JOIN.md](docs/devlog/DEVLOG_JOIN.md).
* **V44 — reject a reading with a reason, empty meters:** the owner rejects a tenant's waiting monthly reading with a reason (`POST /readings/{id}/reject {reason}`); it is kept in `meter_reading_rejections`, the tenant is told (`READING_REJECTED`) and their meter row shows `rejectedReason` until a new reading is sent. The skipped-meter task's reject takes the same optional reason. Meters that no current tenant can read are marked `vacant` in the owner's due list, and the owner is reminded of them when the reading window opens and on the bill date. Details: [docs/devlog/DEVLOG_READINGS_DUE.md](docs/devlog/DEVLOG_READINGS_DUE.md).
* **V45 — move-out rebuild:** tenant request (next 4 cycle ends or any later date, notice shortfall shown, approve/reject), owner Force Vacate (reason, past date allowed, replaces an open one after a warning), Paths A/B/C, the tenancy ends on the vacate date, closing reading tasks N days before (shared per meter and date), no Skip on a Path C closing reading, settlement event (closing reading / Estimate / Proceed without reading, ad hoc charges) and a draft-then-confirm settlement bill that locks and carries the unpaid bills, credits unused rent and the advance. The deposit never pays bills: owner-started, tenant-approved refunds with reminders. Details: [docs/devlog/DEVLOG_MOVEOUT.md](docs/devlog/DEVLOG_MOVEOUT.md).
* **V46 — room change:** the owner ticks rooms to remove and Available rooms to add, picks the date and keeps or edits the total rent (CR-45, CR-46). Final on its date; rent is billed per room for its days, and days already billed get the difference on the next bill. Each meter whose link changes for the tenant gets a move-day reading task N days before (shared with a move-out on the same meter and date). Sub-meter electricity is now split stretch by stretch between readings, day by day among the tenants there (CR-61): equal when nobody changed, by days when someone moved with no reading, empty days get no units, an estimate caps the others. Details: [docs/devlog/DEVLOG_ROOM_TRANSFER.md](docs/devlog/DEVLOG_ROOM_TRANSFER.md).
* **V47 — bill cycle, monthly reading tasks, older reading first, no payments over a draft run:** `properties.cycle_open_days` (1–15; empty = 3 days with sub-meters, else 1) sets how many days before the bill date the cycle opens (CR-53): readings, reminders and one-off charges start then (`CYCLE_NOT_OPEN` before). `GET /properties/{id}/billing-cycle` gives `opensBs`, `closeBs`, `open`, `openDays`. One-off charges: `POST /memberships/{id}/adjustments` (as before), `DELETE /adjustments/{id}` while not on a bill. Each active tenant sub-meter (an empty one too, CR-35) gets a MONTHLY reading task when the cycle opens; it follows the reading (OPEN → LOCKED → DONE, SKIPPED, back to OPEN on reject) and shows as `taskStatus` on the due lists; it is not sent or approved through the task endpoints (`MONTHLY_TASK`). Readings of different kinds may wait together on a meter, but each must fit the others' dates and values (`READING_BELOW_WAITING`, `READING_ABOVE_LATER`), and they are approved oldest first (`OLDER_READING_PENDING`, `olderPendingBs` on the due row; MTR-080). While a later month's bill run is a draft, the owner cannot record or approve a payment on an earlier bill (`RUN_IN_DRAFT`, M05); tenants can still send receipts. Details: [docs/devlog/DEVLOG_READINGS_DUE.md](docs/devlog/DEVLOG_READINGS_DUE.md) → "Batch 40".
* **V48 — advance credit, not-yet-paid reminders, billing calendar:** money paid ahead outside a bill (CR-44): the tenant records it (`POST /memberships/{id}/advance-credits`, optional receipt, one waiting at a time, `CREDIT_PENDING`) and the owner approves or rejects it (`/advance-credits/{id}/approve | reject {reason}`; the tenant can `cancel` while it waits); the owner's own record is approved at once. `GET /memberships/{id}/advance-credits` gives approved, used, available and the records; `GET /properties/{id}/advance-credits/pending` the waiting ones. Approved credit goes on the next bill generated: the deposit shortfall line first (CR-15, added to the deposit when the bills are sent, taken back if they are cancelled), then the month's own charges; the rest carries forward. On the settlement bill it pays first and what is left is refunded with the deposit (`CREDIT_PENDING` blocks the settlement bill while a record waits). Bills show `creditAppliedAmount` / `creditToDepositAmount`. Properties with no late fee send gentle "not yet paid" reminders 3 and 7 days after a bill is sent, then weekly (CR-32, `BILL_UNPAID`). `properties.billing_calendar` (BS or AD) is chosen at creation (`billingCalendar`, CR-57); billing still runs on BS months. Details: [docs/devlog/DEVLOG_TENANTFINANCE.md](docs/devlog/DEVLOG_TENANTFINANCE.md) → "Batch 41".
* **V49 — Vacancy and Penalty settings on the server:** Property Settings → Policies saves to the property (`PUT /properties/{id}`): notice period (`vacancyNoticePeriodDays`), the usual move-out charge (`moveOutChargeAmount`, 0 removes it), and late fees (`penaltyType` NONE/FIXED/PERCENTAGE/PER_DAY, `penaltyFrequency`, `penaltyGraceDays`, `penaltyAmount`, `penaltyCapAmount` where 0 = no cap). Turning late fees off clears their amount and cap; turning them on needs an amount (`PENALTY_AMOUNT_REQUIRED`). The move-out charge is offered on the settlement (`suggestedMoveOutCharge`) for the owner to add, never added by itself. Early departure follows the flow map: the notice shortfall is shown and the owner approves or rejects. Details: [docs/devlog/DEVLOG_PROPERTY.md](docs/devlog/DEVLOG_PROPERTY.md) → "Batch 42".
* **V42 — login with email or phone number:** `POST /auth/login/password {identifier, password}` takes the email or the sign-up phone number (normalised: `+977`, spaces and dashes dropped); older apps sending `email` still work. Sign-up stores the phone in the same 10-digit form; V42 tidies stored numbers and adds `ck_users_phone_format` when every row matches. Errors: `INVALID_CREDENTIALS`, `PHONE_NOT_REGISTERED`, `INVALID_PHONE`, `INVALID_EMAIL`. Same lockout and rate limits as before. Details: [docs/devlog/DEVLOG_AUTH.md](docs/devlog/DEVLOG_AUTH.md).
* **Server:** SSH is key-only, fail2ban is on; take a `pg_dump` before every deploy. A seeded "Test House" is on the server for testing; restore `~/renterp-before-test-seed.dump` to remove it before real users.

**Deployment (2026-11):** branch `temp/signup-no-otp` runs on an AWS EC2 server (Mumbai) behind Nginx, as a systemd service with settings in `/etc/rentlo/rentlo.env`, nightly `pg_dump` backups and a 12 AM–6 AM IST automatic stop. Deploy = build the jar on `temp/signup-no-otp`, copy it to `/opt/rentlo/rentlo.jar` (keep `rentlo.jar.previous`), restart, check `/actuator/health`. Every change is made on `feature/app-integration` first and then merged into `temp/signup-no-otp`; never the other way. Auth/OTP files differ between the two branches, so changes there need their own version on each.

**Rooms on several meters (2026-11-26):** a room may be covered by any number of sub-meters (`CoverageRules` no longer refuses `ROOM_ALREADY_METERED`). `ElectricityEngine` bills each sub-meter's own units and adds them per tenant; "reading pending" notes name the meter and no longer overwrite each other (2026-11-27).

**Forgot Password by email (2026-11-27):** with `MAIL_HOST` set, reset codes are random and emailed (Gmail SMTP in use); `OTP_DEV_FIXED_CODE` no longer applies to emailed codes. Reset by phone needs an SMS provider (not connected yet).

**Hardening (2026-10-28, V25):** fixes from the pre-deployment backend audit — reading-chain integrity, billing-period overlap, draft bills hidden from tenants, one tenant profile per person, safe logging, admin-only KYC decisions, rate limits, penalties, infrastructure meters, notification languages, optimistic locking and more. Every change, API difference and new error code: [docs/devlog/DEVLOG_HARDENING.md](docs/devlog/DEVLOG_HARDENING.md).

**Profile photos (2026-10-28, V26):** `users.photo_file_id`, `PUT/DELETE /api/v1/me/photo`, `photoUrl` in user, tenant-list and tenant-profile responses; owners can see photos of their own tenants and applicants only. V27 adds `users.location` for Edit Profile. [docs/devlog/DEVLOG_PROFILE_PHOTO.md](docs/devlog/DEVLOG_PROFILE_PHOTO.md).

**Forgotten password (2026-10-28, V28):** `POST /api/v1/auth/password/forgot` (code to the account's email or phone) and `/password/reset` (new password, every device signed out, this one logged in). Optional SMTP email (`MAIL_HOST` …) delivers codes to email addresses. [docs/devlog/DEVLOG_PASSWORD_RESET.md](docs/devlog/DEVLOG_PASSWORD_RESET.md).

**Support tickets (2026-10-28, V29):** Contact Support messages — `POST/GET /api/v1/support/tickets` (topic, message, optional `SUPPORT_ATTACHMENT` upload), admin queue and resolve under `/api/v1/admin/support/tickets` with an in-app "Support replied" notification; emailed to `SUPPORT_INBOX` when email is configured. [docs/devlog/DEVLOG_SUPPORT.md](docs/devlog/DEVLOG_SUPPORT.md).

**Rental agreement (2026-10-28, V30):** owners attach the signed agreement (PDF or photo) to a tenancy — `GET/PUT/DELETE /api/v1/memberships/{id}/agreement`; `/me/stay` returns it and the tenant may download it. [docs/devlog/DEVLOG_AGREEMENT.md](docs/devlog/DEVLOG_AGREEMENT.md).

**Notification preferences (2026-10-28, V31):** `GET/PUT /api/v1/me/notification-preferences` stores Notification Setting per account; push toggles decide which notifications are pushed (the in-app list keeps all). [docs/devlog/DEVLOG_NOTIFICATION_PREFS.md](docs/devlog/DEVLOG_NOTIFICATION_PREFS.md).

**`main`:** Phase 5 complete: billing engine, meters and readings, tenancy, tenant finance, and property structure are all implemented and tested.

**Branch `feature/app-integration` (2026-10-02):** the backend now serves the Rentlo Flutter app end to end — authentication and sessions, authorization on every endpoint, files, dashboard, Add Tenant, join by code, My Stay, payments, readings due, move-out, room transfer, requests, owner payment details, account self-service and in-app notifications (migrations V13–V23). Every area has a passing live script. Left before merging: app clean-up and production readiness (SMS / email senders, file storage, push) — see [docs/PR_APP_INTEGRATION.md](docs/PR_APP_INTEGRATION.md). Progress and reasons: [docs/devlog/DEVLOG_APP_INTEGRATION.md](docs/devlog/DEVLOG_APP_INTEGRATION.md); commits: [docs/BRANCH_COMMITS.md](docs/BRANCH_COMMITS.md).

**Not yet built:** the auth flow (OTP via Sparrow SMS, JWT filter, session management). The entities and tables exist from V1, but there is no `AuthController` — hence `permitAll()` security and explicit `ownerUserId` parameters in request bodies where an authenticated principal would normally supply it.