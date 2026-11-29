# Persistent TEST design-table privileges — 02A matrix and 02B acceptance

**Purpose:** Preserve the read-only source matrix from SYS-DB-TEST-FOUNDATION-02A and record the implemented, tested privilege contract from SYS-DB-TEST-FOUNDATION-02B.

**Status:** V23 was applied to the owned Persistent TEST database on 2026-11-25. `morphia3d_test` validated at V23 with 23 successful migrations and no failures. V1–V22 were not changed. The migration changed privileges only; pre/post design-table row counts remained zero. No PROD PREP or Persistent TEST seed data was written.

## Effective privilege matrix

`S` = SELECT, `I` = INSERT, `U` = column-level UPDATE. `D` and TRUNCATE remain denied.

| Table | Effective rights for `app_runtime` | Mutable UPDATE columns | Notes |
|---|---|---|---|
| `design_projects` | S / I / U | `status`, `updated_at`, `row_version` | `row_version` is Hibernate’s optimistic-lock token. Business identity, ownership, prompts, profile version, and create idempotency stay immutable. |
| `design_project_inputs` | S / I | — | Append-only project input rows. |
| `design_reference_sets` | S / I | — | Append-only reference-set identity. |
| `design_reference_set_versions` | S / I / U | `status` | Prompts, ownership, parent and business version number remain immutable. |
| `design_reference_image_versions` | S / I | — | Append-only image versions. |
| `design_reference_set_views` | S / I | — | Append-only version-to-image mappings. |
| `design_model_versions` | S / I / U | `status`, `artifact_key`, `mime_type`, `byte_size`, `sha256`, `provider_task_ref` | Identity, ownership, reference and business version number remain immutable. |
| `design_reference_approvals` | S / I | — | Approval decision, feedback, idempotency and request fingerprint are append-only. |
| `design_model_approvals` | S / I | — | Approval decision, feedback, idempotency and request fingerprint are append-only. |
| `design_pipeline_jobs` | S / I / U | `status`, `provider_task_ref`, `attempt_count`, `lease_until`, `next_attempt_at`, `safe_error_code`, `updated_at` | Identity, owner, stage, target, idempotency and request fingerprint remain immutable. |
| `design_usage_budget_windows` | S / I / U | `reserved_units`, `settled_units`, `updated_at` | Scope, date, limit and ID remain immutable. |
| `design_usage_reservations` | S / I / U | `settled_units`, `status`, `provider_usage_reference`, `settled_at` | Job, owner, windows and reserved units remain immutable. |

IDs are application-generated UUIDs; these 12 tables have no associated sequence requirement. `app_runtime` has no role memberships, schema CREATE, superuser, CREATEROLE, CREATEDB, or BYPASSRLS. No design-table privileges are granted to `PUBLIC`. DELETE, TRUNCATE, table-wide UPDATE, and UPDATE on append-only or protected columns remain denied.

V23 requires the migration identity to own all 12 V14 tables. It removes prior table and column ACLs for `app_runtime` and `PUBLIC` on exactly these tables, grants SELECT/INSERT, then the listed column UPDATE rights. It asserts the effective role boundary and verifies that V20/V22-restricted user and payment access remains restricted. The TEST migration script skips the V15 owner-prerequisite grants when the schema is already at V15 or later.

The six mutable JPA entities use Hibernate `@DynamicUpdate`; otherwise normal entity updates could include unchanged mapped columns that the least-privilege grant intentionally denies. Disposable PostgreSQL tests exercised repository save/dirty checking, optimistic project versioning, worker leases, row locks, and quota updates against the actual `app_runtime` login. Hibernate `ddl-auto=validate` passed.

## Disposable acceptance evidence

Command:

```powershell
$env:MAVEN_OPTS='-Xms64m -Xmx512m -Duser.timezone=Asia/Ho_Chi_Minh'
.\mvnw.cmd -o -B '-Dtest=DesignProjectRuntimePrivilegesPostgresTest,DesignPipelineMigrationPostgresTest,DesignUsageReservationPostgresConcurrencyTest,DesignPipelineReferenceWorkerPostgresTest,DesignPipelineModelWorkerPostgresTest' '-Dqa.build.directory=D:\2Dto3D\.test-environment\backend-build' test
```

Result: 23 tests, 0 failures, 0 errors, 0 skipped. The Testcontainers suite proved:

- V22→V23 upgrade, a V1→V23 fresh path, Flyway validate, and repeat migration with zero changes.
- V23 refuses an injected unrelated `app_runtime` role membership with SQLSTATE `42501`; its failed attempt rolls back. It then clears seeded `PUBLIC` column SELECT and `app_runtime` protected-column UPDATE grants before applying the approved contract.
- Positive SELECT/INSERT across all tables; project creation/detail/history repository reads, reference/model versions, append-only approvals, worker claim/lease, and quota reserve/settle/release.
- Negative SQLSTATE `42501` for DELETE, TRUNCATE, append-only UPDATE, protected-column UPDATE, schema DDL, and SET ROLE.
- Existing project owner-scoped repository lookup returns no row to a different owner. **HTTP cross-owner behavior was not exercised and remains NOT_VERIFIED.** Database grants do not replace application ownership checks.

Independent Database Architect, Security QA, and Backend QA reviewed the migration and evidence. No material privilege-contract finding remains.

## Migration history and recovery

V23 is additive and changes no business data or schema objects. It is not undoable by Flyway. Do not edit V23 or use `flyway repair`, `clean`, or baseline to reverse it. If a later rollback is required, use a new reviewed forward migration to revoke the scoped rights; keep the database at the known schema version and preserve the evidence below.

Pre/post evidence is stored outside the repository under `D:\2Dto3D\.test-environment\reports\SYS-DB-TEST-FOUNDATION-02B`:

- `persistent-test-schema-pre-v23.sql` — schema and ACL-only `pg_dump` snapshot.
- `persistent-test-acl-rowcount-pre-v23.txt` — V22, table owner, role and grant baseline, active-transaction count, and row counts.
- `persistent-test-acl-rowcount-post-v23.txt` — V23 effective grant checks and post-migration row counts.

Authenticated persistent TEST project acceptance and seed fixtures remain deferred to task 02C. No accounts or project rows were created in Persistent TEST during 02B.
