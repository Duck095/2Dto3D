# Design Project Database Privilege Remediation Plan

> **For agentic workers:** Execute this plan in the current workspace; keep disposable PostgreSQL acceptance isolated from Persistent TEST until every review and Gate D check passes.

**Goal:** Give `app_runtime` only the PostgreSQL privileges required for AI Studio’s 12 design tables, prove the contract on disposable PostgreSQL, then migrate and validate Persistent TEST.

**Architecture:** Add V23 as an explicit table and column grant migration. Use column-level UPDATE grants paired with `@DynamicUpdate` on the six mutable entities so generated Hibernate updates include only changed business columns and required version/timestamp columns. Test both upgrade from V22 and a fresh migration path, then exercise the grant boundary with `app_runtime` on a task-owned PostgreSQL container before touching Persistent TEST.

**Tech Stack:** PostgreSQL 16, Flyway 12.4.0, Spring Boot/JPA/Hibernate, JUnit 5, Testcontainers.

**Spec:** User attachment `SYS-DB-TEST-FOUNDATION-02B`, plus `docs/testing/persistent-test-privilege-matrix-02a.md`.

## Global Constraints

- Never change V1–V22 or apply migrations to PROD PREP.
- Never reset Persistent TEST or seed Persistent TEST data.
- No `GRANT ALL`, broad schema grants, owner membership, superuser, DDL, DELETE, or TRUNCATE for `app_runtime` on design tables.
- Keep AI enabled and external providers, payment, and pipeline workers disabled in Persistent TEST.
- Do not expose or print credentials; use only disposable TEST identities in Testcontainers.
- Preserve all pre-existing dirty worktree changes and the running local backend on port 8080.

## Review Focus

- Hibernate may include unchanged mapped columns in updates: capture/prove update SQL after narrow grants.
- PostgreSQL may impose additional privileges for row locks: exercise all repository pessimistic-lock paths using `app_runtime`.
- A future migration or inherited grant could broaden effective rights: assert metadata and direct negative SQL behavior.
- Ownership authorization must remain application-enforced: verify owner-scoped behavior with two disposable identities.
- Fresh and V22-upgrade paths can differ: run both in the same disposable lifecycle and validate repeat migration.

## Plan

### Task 1: Pin the accepted privilege and SQL contract

**Files:** Create a Testcontainers acceptance test under `2Dto3D_BE/src/test/java/com/exe/morphia3d/repository/`; use existing migration-role provisioning and PostgreSQL 16 patterns.

- [x] Write assertions for V22→V23, required SELECT/INSERT on the 12 tables, exact column UPDATE on six mutable tables, and denied append-only UPDATE/DELETE/TRUNCATE/sequence/schema/role access.
- [x] Run the test to confirm the expected missing V23 privileges fail.
- [x] Add real `app_runtime` inserts, selects, status/worker/quota mutations, and locked reads; create prerequisite users through the disposable bootstrap connection only.
- [x] Prove owner-scoped project reads deny cross-owner access; assert immutable identity, ownership, version-number, and approval fields cannot be updated.

### Task 2: Align Hibernate updates with column-level grants

**Files:** Modify the six `entity/Design*.java` mutable entities; add or extend the acceptance test from Task 1.

- [x] Verify generated SQL and failing update behavior for dirty-checking and repository `save` operations on all six entities.
- [x] Add `@DynamicUpdate` only where needed, keeping identity/ownership/version-number and immutable approval content excluded from UPDATE grants.
- [x] Re-run focused disposable updates to prove ordinary status, worker lease, model artifact, and quota lifecycle operations use only the intended columns.

### Task 3: Add V23 and migration-path acceptance

**Files:** Create `2Dto3D_BE/src/main/resources/db/migration/V23__design_project_runtime_privileges.sql`; update the disposable acceptance test and any stale migration-count assertion.

- [x] Write migration checks for the approved privilege contract and protected role attributes/boundaries.
- [x] Run focused migration tests and verify failure until the migration exists.
- [x] Implement explicit revokes scoped to the 12 design tables, then grant SELECT/INSERT and only required column UPDATE.
- [x] Verify fresh V1→V23, upgrade from V22→V23, Flyway validate, Hibernate `validate`, and repeat migration with no pending changes using the task-owned container.

### Task 4: Independent review and disposable acceptance

**Files:** Review candidate migration and test evidence; no reviewer edits implementation files.

- [x] Obtain independent Database Architect and Security QA review before execution against Persistent TEST.
- [x] Run all positive workflow tests with `app_runtime`, including project/history, versions, approvals, worker lease locking, and quota reservation/settle/release.
- [x] Run negative SQL checks for DELETE, TRUNCATE, append-only UPDATE, protected columns, SET ROLE, DDL, and privileges outside the 12 tables.
- [x] Verify owner-scoped authorization independently; report HTTP ownership as NOT_VERIFIED if the disposable harness cannot exercise it.

### Task 5: Apply and validate Persistent TEST

**Files:** Use `scripts/test-environment/Migrate-TestDatabase.ps1`; modify it only if the existing guarded lifecycle cannot apply V23 safely. Update persistent TEST documentation and matrix.

- [x] Reverify database marker, container/volume, port 55433, version V22, table owners, privilege baseline, and active connections.
- [x] Apply V23 only after Gate D and independent reviews pass; do not reset, clean, repair, baseline, or grant manually.
- [x] Flyway validate, verify latest version and effective rights, restart only the owned TEST backend, and verify Hibernate validation, ping/catalog/unauthenticated AI behavior, and provider isolation.
- [x] Remove only disposable resources created by this task; leave Persistent TEST and its backend running in the safe handover state.

