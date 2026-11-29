# AI Studio Provider Operational Controls Implementation Plan

> **For agentic workers:** Implement this approved plan inline. No commits are authorized in this task.

**Goal:** Add shared, durable, admin-controlled GPT Image and Meshy operation state and route normal customer jobs through the existing stage-aware worker without fixed-candidate restrictions.

**Architecture:** V28 adds exactly two disabled provider rows and a restricted SQL mutation function; `app_runtime` receives read-only table access plus execute on that function, with no direct DML. A Spring service combines deployment capability with fresh database state, and the same fail-closed gate is checked at claims and every outbound provider request. `persistent-test` keeps its current candidate and sentinel controls unchanged.

**Tech Stack:** Java 17, Spring Boot, Spring Security, JDBC/JPA, PostgreSQL, Flyway, JUnit 5, Testcontainers, local mocked HTTP/fake providers.

**Spec:** `C:\Users\Duck\.codex\attachments\acd3997b-3aa4-4e60-91af-41f701b3e7ed\Văn bản đã dán.txt` (SYS-AI-STUDIO-OPERATIONAL-SIMPLIFICATION-03).

## Global Constraints

- Do not read/store provider credentials in the operational-state table.
- GPT Image and Meshy default disabled; missing state and database errors deny dispatch.
- Admin mutations require `ROLE_ADMIN`, authenticated actor identity, and expected state version.
- Do not grant `app_runtime` broad INSERT, UPDATE, DELETE, TRUNCATE, ownership, or role membership.
- Preserve the live-acceptance fixed candidate and stop sentinel in active Persistent TEST.
- Use disposable PostgreSQL only; do not migrate Persistent TEST or Main.
- No paid provider requests, new infrastructure, Admin UI, commit, push, merge, or deployment.

## Review Focus

- Missing provider row/database outage: no job claim or outbound call; test fail-closed behavior.
- Concurrent admin state writes: stale version returns conflict and cannot overwrite newer state.
- Disabled provider queue head: it must not block an enabled provider's eligible stage.
- Stop after claim but before POST: defer safely and preserve reservation; test no provider submission.
- Stop during multi-request GPT Image/Meshy work: no new requests; preserve known task IDs or UNKNOWN, never auto-resubmit.

---

### Task 1: V28 Operational State and Restricted Mutation Contract

**Files:**
- Create: `2Dto3D_BE/src/main/resources/db/migration/V28__ai_provider_operational_state.sql`
- Modify: `2Dto3D_BE/src/test/java/com/exe/morphia3d/test/support/PostgresTestRoleProvisioning.java`
- Create: `2Dto3D_BE/src/test/java/com/exe/morphia3d/repository/AiProviderOperationalStateMigrationPostgresTest.java`

**Interfaces:**
- Creates `public.ai_provider_operational_state` with provider key, `dispatch_enabled`, `emergency_stopped`, `updated_by_user_id`, `updated_at`, and `version`.
- Seeds exactly `GPT_IMAGE` and `MESHY`, both disabled.
- Creates a narrowly scoped optimistic update function callable by `app_runtime`; no direct runtime DML. Require the restricted NOLOGIN/NOINHERIT mutation-owner role, following existing command-owner patterns.

- [ ] Write failing disposable-Postgres tests for fresh V1–V28, V27–V28 upgrade, exactly two disabled rows, constraints, column read allowlist, no direct app_runtime DML/ownership, allowed function execute, denied non-admin actor, and stale-version conflict.
- [ ] Run migration test and confirm failures identify the absent V28 contract.
- [ ] Implement V28 and disposable role provisioning; do not touch live database role provisioning.
- [ ] Run migration test, Flyway validate, and Hibernate schema validation against disposable PostgreSQL.

### Task 2: Provider State Service and Admin API

**Files:**
- Create: `2Dto3D_BE/src/main/java/com/exe/morphia3d/design/AiStudioProvider.java`
- Create: `2Dto3D_BE/src/main/java/com/exe/morphia3d/design/ProviderDispatchGate.java`
- Create: `2Dto3D_BE/src/main/java/com/exe/morphia3d/design/ProviderOperationalState.java`
- Create: `2Dto3D_BE/src/main/java/com/exe/morphia3d/design/ProviderOperationalStateRepository.java`
- Create: `2Dto3D_BE/src/main/java/com/exe/morphia3d/design/ProviderOperationalStateService.java`
- Create: `2Dto3D_BE/src/main/java/com/exe/morphia3d/controller/AiStudioProviderAdminController.java`
- Create: request/response DTOs under `2Dto3D_BE/src/main/java/com/exe/morphia3d/dto/ai/`
- Modify: `2Dto3D_BE/src/main/java/com/exe/morphia3d/config/SecurityConfig.java`
- Create: focused service/controller/security tests.

**Interfaces:**
- `ProviderDispatchGate.isDispatchAllowed(AiStudioProvider provider)` returns false for disabled deployment capability, missing rows, stopped state, or any database read failure; performs a fresh DB read per call.
- `ProviderOperationalStateService.update(provider, dispatchEnabled, emergencyStopped, expectedVersion, actorUserId)` returns the new state or a conflict.
- Admin API: GET current provider states and PUT one provider state with expected version. No secret fields or new UI.

- [ ] Add failing tests for default denial, provider independence, database failure, ADMIN success, USER denial, authenticated actor recording, and optimistic concurrency conflict.
- [ ] Run focused tests and verify failures.
- [ ] Implement repository/service/API and exact `ROLE_ADMIN` route protection.
- [ ] Re-run focused tests, including sanitized unavailable-state responses.

### Task 3: Provider-Aware Queue and Safe Stop Boundaries

**Files:**
- Modify: `2Dto3D_BE/src/main/java/com/exe/morphia3d/design/DesignPipelineWorker.java`
- Modify: `2Dto3D_BE/src/main/java/com/exe/morphia3d/repository/DesignPipelineJobRepository.java`
- Modify: `2Dto3D_BE/src/main/java/com/exe/morphia3d/design/DesignProviderConfiguration.java`
- Modify: `2Dto3D_BE/src/main/java/com/exe/morphia3d/design/HttpGptImageTransport.java`
- Modify: `2Dto3D_BE/src/main/java/com/exe/morphia3d/design/HttpMeshyTransport.java`
- Modify focused worker/transport tests.

**Interfaces:**
- Stage mapping: `REFERENCE_IMAGE` requires GPT Image; `MODEL_MESH` requires Meshy.
- General profiles claim only stages whose provider is effectively enabled; repository query filters by eligible stages so disabled-provider jobs do not block enabled work.
- `persistent-test` retains the exact current fixed-candidate and file-sentinel path; no launcher or sentinel modification.
- Before-first-POST stop safely defers the job with reservation intact. After any possibly dispatched POST, retain existing UNKNOWN/no-redispatch behavior. No database transaction spans a provider request.

- [ ] Add failing fake-provider tests for stage selection, disabled queue-head bypass, multiple workers observing changed DB state, pre-POST deferral, and reservation retention.
- [ ] Add failing mocked-transport tests for GPT Image and Meshy stop checks at each outbound call, no later POST after stop, known Meshy task polling without resubmission, and unknown outcome after uncertain submission.
- [ ] Run focused tests to verify failures.
- [ ] Implement the gate checks and safe deferral without removing TEST acceptance controls.
- [ ] Run focused worker and transport tests.

### Task 4: TEXT, IMAGE, MULTI, and Reference Edit Worker Coverage

**Files:**
- Modify: `2Dto3D_BE/src/test/java/com/exe/morphia3d/repository/DesignPipelineReferenceWorkerPostgresTest.java`
- Modify: `2Dto3D_BE/src/test/java/com/exe/morphia3d/repository/DesignPipelineModelWorkerPostgresTest.java` only if needed for Meshy gate.
- Modify: test fake providers only if a specific observable fixture is missing.

- [ ] Add failing initial IMAGE worker end-to-end test with one stored mock input; assert four validated output views, pinned revision, owner isolation, settled reservation, and no real HTTP.
- [ ] Add/retain TEXT and MULTI fake-provider paths and full-set edit lineage coverage under enabled operational rows.
- [ ] Run targeted tests to confirm IMAGE coverage fails before implementation/configuration updates.
- [ ] Implement only the minimal test fixture/configuration needed; do not alter customer contracts or provider prompts.
- [ ] Run all four workflow cases against disposable PostgreSQL and fake providers.

### Task 5: Integrated Disposable Validation and Review Handoff

**Files:**
- Only focused tests or implementation files exposed by Tasks 1–4.

- [ ] Run V28 fresh and upgrade migration tests; Flyway validation; Hibernate schema validation; direct privilege checks.
- [ ] Run focused admin, worker, transport, queue, reservation, and security regressions.
- [ ] Verify current Persistent TEST remains V27 with its candidate/reservation and sentinel unchanged using read-only checks; do not run its migration.
- [ ] Run `git diff --check` only for newly changed paths and report pre-existing whitespace separately.
- [ ] Request independent source/test QA review; address critical/important findings with RED→GREEN tests.
- [ ] Report changed files, exact results, untested scope, and pending SYSTEM review. Do not commit.

## Pre-production security consideration: shared `app_runtime` actor identity

V28's `admin_set_ai_provider_operational_state` function accepts a caller-supplied administrator user ID. It verifies that the ID belongs to an active ADMIN and enforces the expected state version, but PostgreSQL cannot verify that this ID is the principal authenticated by the HTTP request because application connections share the `app_runtime` role.

The current application boundary is `AdminAiProviderStateController`: it requires an active administrator `UserPrincipal` and passes that principal's ID to the function. A party able to use the shared `app_runtime` database credential directly can call the function and supply any active administrator ID; the function does not bind its audit actor to a database-authenticated user. Direct table DML remains denied, but function execution is an intentional state-mutation capability.

Before production release, explicitly assess and record acceptance of this trusted-application boundary, including protection of the runtime credential and exposure to arbitrary SQL execution. If stronger database-verifiable actor identity is required, obtain separate security/design authorization for that change. This note does not authorize another migration, change V28, re-arm LIVE dispatch, or alter the TEST sentinel, candidate, or reservation.
