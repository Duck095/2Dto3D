# V29 Runtime Privilege Contract Remediation Plan

> **For agentic workers:** Execute inline using TDD. No commits.

**Goal:** Add the narrow V30 column grants required for V29 design operations to persist under `app_runtime`.

**Architecture:** Preserve V23/V29 and append one Flyway migration granting UPDATE only to verified mutable columns on the three design tables. Extend disposable PostgreSQL tests so Flyway validates through V30 and the actual `app_runtime` connection proves allowed writes plus denied immutable/schema/role operations.

**Tech Stack:** PostgreSQL 16, Flyway, Spring Boot/JPA, JUnit 5/Testcontainers.

**Spec:** User C2C `AI-STUDIO-V29-RUNTIME-PRIVILEGE-01`.

## Global Constraints

- Do not edit V23 or V29.
- Do not migrate Persistent TEST; it remains V29.
- Do not create V31 or apply V30 to Persistent TEST.
- Do not contact providers or change Main, Stable, Payment, Admin3D, or Production.
- Do not grant table-wide UPDATE, DELETE, TRUNCATE, ownership, role membership, or schema CREATE.
- Do not commit or push.

## Review Focus

- Analyze writes printability evidence and metadata; cover enqueue, task reference, completion, failure and UNKNOWN persistence.
- Retexture/Split/Repair write new output lineage plus task/artifact/metadata/status; preserve immutable source/lineage fields.
- Credit settlement updates job consumption and reservation/budget fields already granted by V23.
- Final design writes only finalization columns on project rows.
- Runtime privilege assertions must use an actual `app_runtime` PostgreSQL login.

### Task 1: Inventory and migration

**Files:** Create `2Dto3D_BE/src/main/resources/db/migration/V30__design_model_operations_runtime_privileges.sql`.

- [x] Inventory V29 entity writes and map each update to exact columns.
- [x] Add only required column-level UPDATE grants for model operation/printability metadata, job credit accounting, and final design fields.
- [x] Assert no table-level write or schema/role privilege changes.

### Task 2: Runtime PostgreSQL acceptance

**Files:** Modify `DesignProjectRuntimePrivilegesPostgresTest.java` and focused runtime persistence tests if needed.

- [x] First assert expected V30 privileges and attempt real `app_runtime` writes before migration changes; observe RED.
- [x] Test V1–V30 Flyway migrate/validate and Hibernate validation on disposable PostgreSQL.
- [x] Exercise allowed Analyze, operation metadata/outputs, credit settlement, and finalization persistence via `app_runtime`.
- [x] Prove immutable identities/lineage, DELETE/TRUNCATE, role membership, and schema CREATE remain denied.
- [x] Run focused regression suites; do not run broad unrelated test suites.

**Cutover:** Not part of this plan; Persistent TEST remains V29 pending SYSTEM review.
