# Persistent TEST Backend Recovery Plan

> Native execution in this session. Database audit agents are read-only.

**Goal:** Start the existing isolated TEST backend on 127.0.0.1:8081 with the AI feature gate enabled and all external providers disabled.

**Architecture:** Add a single-profile `persistent-test` activation mode to the existing media activation guard. It uses the existing filesystem artifact store and QA-disabled media behavior. Cloudinary GLB delivery is registered only in modes with a Cloudinary client; disabled modes receive a fail-closed provider. The QA profile and default-off application properties remain unchanged.

**Tech Stack:** Java 17, Spring Boot, JUnit 5, Maven wrapper, PowerShell, Docker PostgreSQL 16.16.

**Spec:** `C:/Users/Duck/.codex/attachments/6688ee86-4767-4bb5-b10d-9343f1ff9772/Văn bản đã dán.txt`

## Global Constraints

- Do not recreate or reset `morphia3d_test`; do not execute a migration or manual grant.
- Preserve all existing user changes, especially Cloudinary GLB delivery and security tests.
- Keep QA profile restrictions, production defaults, authentication, and authorization intact.
- No live AI, Cloudinary, payment, or production storage/database calls.
- Use isolated Maven output and backend port 8081; do not stop unrelated services.

## Review Focus

- Mixed active profiles must fail closed; only `persistent-test` by itself is accepted.
- QA live media must still require explicit approval and valid QA credentials.
- Disabled GLB delivery must return unavailable without signing, network access, or URL fallback.
- Persistent TEST launcher must verify DB marker, identity, port, and artifact root before startup.
- AI may be enabled only in Persistent TEST; commerce/payment/admin gates and workers remain disabled.

## Tasks

### Task 1: Persistent TEST activation and provider isolation

Files: `QaMediaActivation`, `QaMediaModeCondition`, `FeatureGateConfiguration`, new `application-persistent-test.properties`, targeted configuration tests, and QA media/provider wiring tests.

Write regression tests first for single-profile acceptance, mixed-profile and live-setting rejection, AI-only feature-gate activation, and provider-disabled bean selection. Then implement the mode, default-off properties, and conditional Cloudinary/disabled media beans. Existing QA live and non-QA behavior must remain covered.

### Task 2: Fail-closed Cloudinary GLB provider wiring

Files: existing `CloudinaryGlbAssetProvider`, a disabled `GlbAssetProvider`, bean conditions, and targeted provider/context tests.

Write regression tests for disabled-mode context startup and 503 without invoking any Cloudinary client or URL fallback. Register the existing Cloudinary provider only when validated mode supplies a Cloudinary bean; retain the disabled implementation for QA-disabled and Persistent TEST. Run current private delivery, authentication, HEAD, range, and streaming tests.

### Task 3: Isolated launcher, runtime, smoke, and handover

Files: `Initialize-TestEnvironment.ps1`, `Start-TestBackend.ps1`, `Stop-TestBackend.ps1` only if needed, and `docs/testing/persistent-test-environment.md`.

Update the local runtime config to the new profile and fail-closed target checks. Compile main and test sources to the isolated build root, run targeted tests, then start the TEST backend and verify ping, catalog, identity/auth, AI gate, providers, and database identity. Do not seed; do not exercise Design Project persistence pending 02B.

### Task 4: Read-only privilege matrix

Database Architect and Migration Engineer independently inspect the 12 design tables, application operations, and migrations. They do not connect to a database, edit files, grant privileges, or execute migrations. Deliver a least-privilege proposed migration and negative-test plan for SYSTEM review under 02B.
