# Persistent local TEST environment

This environment is separate from PROD PREP and intended for repeatable development and API acceptance. It uses a dedicated PostgreSQL 16.16 container, Docker volume, credentials, and local artifact root. It binds only to `127.0.0.1`.

## Prerequisites and boundaries

- Windows PowerShell 7, Docker Desktop with Compose, Java 17, and the repository Maven wrapper.
- The checked-in Compose file pins the PostgreSQL image digest used by the verified PostgreSQL 16.16 image.
- The database container has a 512 MiB memory cap, one CPU, and data volume `2dto3d-test-pg16-data`.
- PROD PREP remains at `127.0.0.1:55432`; TEST uses `127.0.0.1:55433`. TEST Backend uses `127.0.0.1:8081`.
- The TEST database name is `morphia3d_test`. Its database comment and Docker labels act as safety markers used by provisioning, migration, seed, and reset scripts.
- The runtime role is `app_runtime`. The migration identity is `test_migrator`; its credentials are separate. Internal function/table owner roles are NOLOGIN and are not runtime-role members.
- Runtime activates the dedicated `persistent-test` profile by itself and loads TEST-only overrides from `D:\2Dto3D\.test-environment\config\application-persistent-test.properties`. The profile enables only the AI feature gate. Commerce, payment, GPT Image, Meshy, media reconciliation, and pipeline workers remain disabled. Media uploads and GLB delivery use fail-closed unavailable adapters; no Cloudinary client is constructed. The profile rejects mixed active profiles and QA media-live settings. The `persistent-test` profile permits the isolated Frontend origin `http://127.0.0.1:3001`; PROD does not. Flyway stays disabled at runtime; Hibernate uses `validate`.
- `application-test.properties` remains a disposable Testcontainers profile (`create-drop`); do not use it as the persistent TEST runtime.
- Do not place production customer data, credentials, or assets in TEST. TEST products and media are synthetic fixtures, not approved catalog or print-ready assets.

## Provision and migrate

Run from the Monorepo directory:

```powershell
Set-Location D:\2Dto3D\2Dto3D_Monorepo
.\scripts\test-environment\Initialize-TestEnvironment.ps1
.\scripts\test-environment\Provision-TestDatabase.ps1
.\scripts\test-environment\Migrate-TestDatabase.ps1
```

Initialization creates local-only credentials under `D:\2Dto3D\.test-environment\secrets`, secures that directory to the current Windows account and SYSTEM, and starts the owned PostgreSQL container. It will not replace partial credentials or reuse a name without matching TEST labels and volume identity.

Provisioning creates the isolated roles and the `morphia3d_test` database only inside `2dto3d-test-pg16`. Migration runs V1–V14 first on a fresh schema, grants the NOLOGIN `admin3d_owner` only `USAGE, CREATE` on `public` and `REFERENCES` on the V1/V2 foreign-key target tables (`model_3d`, `media_asset`, `materials`, `users`), then runs V15–V23 with Flyway 12.4.0. This satisfies the ownership assumptions without changing historical migrations or granting runtime membership. V23 grants `app_runtime` only the reviewed design-table rights in [the privilege matrix](persistent-test-privilege-matrix-02a.md). On an existing V15+ database, the migration script does not repeat the V15 prerequisite grants. Flyway validates the result and the script checks the migration history against the latest source migration. Do not use `flyway clean`, baseline a fresh database, or migrate the PROD PREP instance.

## Build and start Backend

```powershell
.\scripts\test-environment\Build-TestBackend.ps1
.\scripts\test-environment\Start-TestBackend.ps1
```

The package build uses an isolated output directory and skips test compilation. The startup script verifies the owned TEST container, volume, loopback port, DB marker, database URL, runtime username, and artifact root before launching. It strips inherited Spring/JVM/provider/worker/payment overrides from the Java child environment, then restores the caller environment. It checks `/api/auth/ping`, catalog DB access, and that the AI route remains authentication protected while its feature gate is enabled. Logs are under `D:\2Dto3D\.test-environment\logs`.

The Persistent TEST overrides read DB connection values from the local runtime environment file and use `D:\2Dto3D\.test-environment\design-artifacts` as the absolute FilesystemDesignArtifactStore root. GPT Image and Meshy transports use the existing unavailable implementations; Cloudinary upload and GLB delivery are unavailable without a real client. No live provider request is made during startup or the unauthenticated smoke checks.

## Start TEST Frontend

```powershell
.\scripts\test-environment\Start-TestFrontend.ps1
```

The launcher checks that port 3001 is free and Backend 8081 is reachable, then starts the existing Vite app at `http://127.0.0.1:3001` with `BACKEND_PORT=8081`, `VITE_FEATURE_AI_STUDIO=true`, and automatic browser opening disabled. It restores the calling PowerShell environment after launch, records only the TEST process PID, and writes logs under the local TEST root. It does not alter `.env.local`, the default Vite proxy, or the existing Frontend on port 3000. The browser smoke uses a fresh Playwright context and only the local TEST accounts.

## Seed data

```powershell
.\scripts\test-environment\Seed-TestData.ps1
```

The seed creates Customer A and Customer B through the ordinary registration/login API, so both receive the default `USER`/`ACTIVE` contract and normal password hashing. It creates idempotent TEXT, IMAGE, and MULTI draft projects for Customer A and a TEXT project for Customer B, without enqueueing generation or inventing completed results. Synthetic 32×32 PNGs and a minimal triangle GLB are stored locally; their byte counts and SHA-256 digests are recorded in `D:\2Dto3D\.test-environment\fixtures\manifest.json`.

The Admin TEST identity is bootstrapped by `Provision-TestAdmin.ps1`, which reuses the full seed target guard, applies the exact TEST container/database/volume/marker/port checks, uses the current BCrypt encoder through a stdin-only Java helper, and creates only `admin@2dto3d.test` as `ADMIN/ACTIVE`. It never updates an existing password or role and verifies login after provisioning. The employee account is registered normally as `USER/ACTIVE`. The staff-management API currently cannot insert `staff_profiles` or `staff_profile_audit` because `app_runtime` has no INSERT on those tables. `Provision-TestEmployeeProfile.ps1` is the reviewed TEST-only fallback: it leaves runtime grants and user roles unchanged, creates a pending profile, records the CREATE audit event, transitions it to ACTIVE, and records the matching status audit event in one guarded transaction.

`Seed-TestCatalogFixtures.ps1` creates two synthetic colors, two materials, and three material/color relationships through Admin APIs. There is no standalone products table; product catalog entries are backed by real `model_3d` rows and media assets. Because the TEST media adapter is fail-closed, this task does not create fake product/model records from the triangle fixture. The GLB fixture is not a product or print-ready model.

All test credentials remain in ACL-protected local `secrets\accounts.json`; scripts never print credentials or JWTs. Seed and bootstrap scripts validate existing state on rerun and do not duplicate or rewrite identities/fixtures.

## Start, stop, and reset

```powershell
.\scripts\test-environment\Stop-TestBackend.ps1
.\scripts\test-environment\Stop-TestFrontend.ps1
.\scripts\test-environment\Stop-TestDatabase.ps1
.\scripts\test-environment\Start-TestDatabase.ps1
```

Stopping the database preserves its named volume. Stop the TEST Frontend and Backend before stopping PostgreSQL. The existing PROD PREP stack and Monorepo FE/BE processes are not managed by these scripts.

Reset is destructive and never runs automatically. Preview first, then confirm explicitly:

```powershell
.\scripts\test-environment\Reset-TestEnvironment.ps1 -ConfirmReset -WhatIf
.\scripts\test-environment\Reset-TestEnvironment.ps1 -ConfirmReset
```

Reset verifies task labels, database marker, and volume labels before removing only the TEST container/volume and TEST artifact contents. It preserves local secrets, scripts, and fixtures. If any identity check fails, it stops without deleting.

## Troubleshooting and evidence

- Port conflicts: scripts refuse to start if a required port is occupied. They do not select a different port silently.
- Low memory: database is capped at 512 MiB. Recheck host availability before building or starting a second Backend; do not stop unrelated services to free memory.
- Migration prerequisite failure: inspect Flyway output and current role prerequisites. Do not repair or skip a migration to force success.
- API startup: inspect task-owned Backend logs; do not print local environment or secret files. Persistent TEST is validated at Flyway V23 with Hibernate `validate`; the runtime role has the scoped design-table privileges documented in the matrix. Design Project owner filtering is exercised over HTTP. Do not add runtime grants as an ad hoc troubleshooting step.
- Maven verification: use the isolated target directory and targeted test set first. DB-backed design tests must use disposable TEST data and must not target PROD PREP.

## Known limitations at handover

- The Admin and Employee test identities and material/color fixtures are seeded and rerun-safe. The Employee staff profile uses the reviewed TEST-only provisioning path because the staff API cannot write under the existing least-privilege contract.
- V23 grants `app_runtime` SELECT/INSERT on the 12 design tables and column-level UPDATE only on the six mutable workflow tables. DELETE, TRUNCATE, table-wide UPDATE, protected-column UPDATE, sequences, schema CREATE, role membership, and PUBLIC access remain denied. See [the 02A matrix and 02B acceptance report](persistent-test-privilege-matrix-02a.md).
- The browser smoke passes homepage, catalog route, login, Studio navigation, TEXT/IMAGE/MULTI mode switching, three seeded history items, IMAGE/MULTI restore, and desktop/mobile layout. It makes no project writes or generation requests and reads both uploaded fixtures. One existing legacy history request, `GET /api/ai-studio/generations/history`, returns HTTP 500 because `app_runtime` has no SELECT on the legacy generation tables. The UI shows its history warning; Design Project history and restore work. Do not widen privileges without a separate review and approval.
- Admin staff API reads work, but creating the profile through the application fails with HTTP 500: `app_runtime` lacks INSERT on `staff_profiles` and `staff_profile_audit`. The TEST-only fallback creates the synthetic fixture and corresponding audit trail without changing that grant contract.
- The catalog schema has no independent product table. Public product catalog rows require actual model/media records, while the TEST media provider is intentionally unavailable. Product group metadata for keychain, click keychain, night light, and figure is therefore not represented by fabricated model rows.
- This environment does not enable live providers, payments, or media services. Viewer and print readiness are not established by the synthetic triangle fixture. The Stage 01 `Generate Model` English label finding remains open; this task did not change Studio-wide language.
