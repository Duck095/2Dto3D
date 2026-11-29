# Persistent TEST Foundation 02C — C2C execution report

**Status:** PARTIAL  
**Task:** `SYS-DB-TEST-FOUNDATION-02C`  
**Workspace:** `D:\2Dto3D\2Dto3D_Monorepo`  
**Baseline:** `main` at `3ee644b63559eb7c6971c8b21f55731d1c4fdc04`; the checkout was already dirty, and existing changes were preserved.  
**Execution:** Primary agent implementation with read-only specialist reviews. No commit, push, deploy, reset, or migration was performed.

## Acceptance summary

| Gate | Result | Evidence |
|---|---|---|
| A — Persistent TEST identity | PASS | `D:\2Dto3D\.test-environment\reports\SYS-DB-TEST-FOUNDATION-02C\persistent-test-before-seed-counts.txt`; seed `-ValidateOnly` |
| B — Seed target guards | PASS | `scripts/test-environment/Tests/Seed-TestData.Guards.Tests.ps1`; 20 passed, 0 failed |
| C — Customers and projects | PASS | `seed-rerun-final.txt`; four projects, 3 inputs, exact history and idempotent manifest preservation |
| D — HTTP ownership | PASS | `ownership-acceptance-final.txt`; owner reads 200, cross-owner 404, unauthenticated 401, USER→ADMIN 403, mutation rejected without row changes |
| E — Admin and Employee | PASS WITH API LIMITATION | `admin-bootstrap-rerun.txt`, `employee-bootstrap-api-rerun.txt`, `employee-profile-rerun.txt`; Admin SQL fallback reviewed, Employee API cannot INSERT due existing grants, guarded fixture fallback preserves audit and role |
| F — Catalog fixtures | PARTIAL | `catalog-fixture-rerun.txt`; 2 colors, 2 materials, 3 relationships. No product/model rows were fabricated because the product API requires real media and the TEST media adapter is unavailable. |
| G — Artifact storage | PASS | `seed-rerun-final.txt`; 3 files (330 bytes) in TEST artifact root; both IMAGE and MULTI content restored by browser |
| H — Frontend TEST | PARTIAL | Browser evidence under local TEST evidence folder; core flows pass, while legacy generation history returns one HTTP 500 because runtime SELECT is denied |
| I — Final acceptance | PARTIAL | Core project workflow and security acceptance pass; known catalog and legacy-history limitations remain |
| J — Handover | PASS | [persistent-test-environment.md](persistent-test-environment.md), start/stop scripts, this report |

## Mandatory C2C fields

```text
C2C_STATUS: PARTIAL
TASK_ID: SYS-DB-TEST-FOUNDATION-02C
WORKSPACE_VERIFIED: D:\2Dto3D\2Dto3D_Monorepo
GIT_BASELINE: main / 3ee644b63559eb7c6971c8b21f55731d1c4fdc04; pre-existing dirty checkout preserved
AGENT_EXECUTION_MODE: primary execution with read-only specialist reviews
AGENTS_ACTUALLY_LAUNCHED: security_seed_review, backend_qa_02b, frontend_test_review, catalog_artifact_review
LOADED_SKILLS: superpowers using-superpowers, brainstorming, writing-plans, using-git-worktrees, executing-plans, test-driven-development, verification-before-completion, dispatching-parallel-agents, systematic-debugging; playwright-cli; 2dto3d studio-producer, system-architect, backend-developer, identity-access-specialist, API-engineer, database-architect, DevSecOps-engineer, frontend-developer, backend-QA, frontend-QA, security-QA, test-results-analyzer
APPLIED_SKILLS: target-scoped planning/debugging, TDD for seed serialization and CORS, Playwright isolated browser smoke, specialist security/API/catalog reviews, evidence-backed verification
FILE_OWNERSHIP: primary agent edited scoped seed, provisioning, TEST Frontend, CORS, and documentation files; reviewers made no edits
GATE_A_PREFLIGHT: PASS; persistent TEST container, database marker, volume, loopback port, profile, V23, runtime identity, and provider flags verified
GATE_B_SEED_SCRIPT: PASS; strict target guard, ValidateOnly, integrity-safe fixture handling, Pester 20/20
GATE_C_CUSTOMER_PROJECT_SEED: PASS; Customer A/B and TEXT/IMAGE/MULTI plus Customer B TEXT
GATE_D_HTTP_OWNERSHIP: PASS; cross-owner and unauthenticated denial verified; mutation row counts unchanged
GATE_E_ADMIN_EMPLOYEE_BOOTSTRAP: PASS WITH API LIMITATION; Admin bootstrap and rerun PASS; Employee API insert denied by existing grants; guarded audited fallback and self-context PASS
GATE_F_CATALOG_FIXTURES: PARTIAL; colors/materials/relationships PASS; product groups not represented by fake model records
GATE_G_ARTIFACT_STORAGE: PASS; IMAGE/MULTI file checksums, private content reads, and browser restores PASS
GATE_H_FRONTEND_TEST: PARTIAL; browser flows PASS; one legacy generation-history request returns 500
GATE_I_FINAL_ACCEPTANCE: PARTIAL
GATE_J_HANDOVER: PASS
CUSTOMER_A_READY: YES
CUSTOMER_B_READY: YES
ADMIN_TEST_READY: YES (ADMIN/ACTIVE; password stored only in local protected secrets)
EMPLOYEE_TEST_READY: YES (USER/ACTIVE with ACTIVE staff profile and audit trail; role unchanged)
TEXT_PROJECT_READY: YES
IMAGE_PROJECT_READY: YES
MULTI_PROJECT_READY: YES
PROJECT_HISTORY: PASS (A=3, B=1)
PROJECT_RESTORE: PASS (IMAGE and MULTI browser restores)
ARTIFACT_UPLOAD_READ: PASS (3 stored files, 330 bytes; checksum verified)
HTTP_CROSS_OWNER_DENIAL: PASS (404)
SEED_RERUN_RESULT: PASS; manifest preserved, no duplicate projects/users
CATALOG_FIXTURES: PARTIAL; 2 TEST colors, 2 TEST materials, 3 material-color links; no products table
MATERIAL_COLOR_FIXTURES: PASS
GLB_FIXTURE_STATUS: SYNTHETIC 620-byte triangle fixture hash-validated; not used as a product or print asset
TEST_DATABASE_IDENTITY: morphia3d_test / PostgreSQL 16.16 / 2dto3d-test-pg16 / volume 2dto3d-test-pg16-data / 127.0.0.1:55433
FLYWAY_VERSION: V23; 23 successful, 0 failed
TEST_BACKEND_URL: http://127.0.0.1:8081
TEST_FRONTEND_URL: http://127.0.0.1:3001
FE_BE_DB_CONNECTION_VERIFIED: YES; Vite proxy reads TEST colors through 3001→8081→morphia3d_test; login and project/artifact reads succeeded
AI_FEATURE_GATE: ON
EXTERNAL_PROVIDER_FLAGS: GPT Image OFF; Meshy OFF; legacy generation workers OFF; design workers OFF; media reconciliation OFF; commerce/payment OFF
LIVE_PROVIDER_CALL_COUNT: 0
BROWSER_SMOKE_RESULTS: homepage/catalog/login/studio modes/history/image restore/multi restore/provider-unavailable notice/desktop/mobile all pass; 0 generation mutations; 0 project writes; 2 artifact reads; 0 page errors; 1 legacy-history HTTP 500 and console resource error
TEST_RESULTS: Pester 20 passed/0 failed; SecurityConfigCorsTest 7 passed/0 failed; Playwright browser smoke core flows pass with known HTTP 500
CHANGED_FILES: scripts/test-environment/Seed-TestData.ps1; Test-SeedEnvironmentIdentity.psm1; Tests/Seed-TestData.Guards.Tests.ps1; Test-TestProjectOwnership.ps1; Provision-TestAdmin.ps1; Provision-TestEmployee.ps1; Provision-TestEmployeeProfile.ps1; Seed-TestCatalogFixtures.ps1; Start-TestFrontend.ps1; Stop-TestFrontend.ps1; Test-TestFrontendBrowserSmoke.cjs; 2Dto3D_BE/src/main/java/com/exe/morphia3d/config/SecurityConfig.java; 2Dto3D_BE/src/test/java/com/exe/morphia3d/config/SecurityConfigCorsTest.java; docs/testing/persistent-test-environment.md; docs/testing/persistent-test-foundation-02c.md; local ignored helper D:\2Dto3D\.test-environment\tools\BCryptFromStdin.java and local TEST evidence/credentials. Existing dirty 02A/02B edits and other user work were preserved.
COMMANDS_EXECUTED: Seed-TestData.ps1 -ValidateOnly and rerun; Test-TestProjectOwnership.ps1; Provision-TestAdmin.ps1 twice; Provision-TestEmployee.ps1; Provision-TestEmployeeProfile.ps1 twice; Seed-TestCatalogFixtures.ps1 twice; Start/Stop-TestFrontend.ps1; Stop/Build/Start-TestBackend.ps1; Invoke-Pester Seed-TestData.Guards.Tests.ps1; mvnw -o -Dtest=SecurityConfigCorsTest test; node --check and Playwright browser smoke
INDEPENDENT_QA_EVIDENCE: security_seed_review cleared Admin bootstrap and Employee fallback after static reviews; backend_qa_02b reviewed cross-owner mutation; catalog_artifact_review reviewed product/staff contracts; frontend_test_review reviewed FE routes/proxy approach
PROD_PREP_IMPACT: NONE; ports 55432, 8080, and 3000 were not changed; no PROD PREP queries/writes
RUNTIME_STATUS_AFTER_TASK: TEST database, Backend 8081, and Frontend 3001 left running; original FE/BE remain untouched
REMAINING_BLOCKERS: legacy GET /api/ai-studio/generations/history is HTTP 500 because app_runtime has no SELECT on legacy generation tables; staff API profile creation fails because app_runtime has no INSERT on staff profile/audit tables (TEST-only fallback used)
REMAINING_LIMITATIONS: product/media records unavailable with fail-closed TEST media adapter; app_runtime grants and migrations intentionally unchanged; English Generate Model label finding remains open; no live generation was called
TEST_ENVIRONMENT_READY: PARTIAL
AI_STUDIO_STAGE_01_RESUME_READY: YES
FOUNDATION_MASTER_TASK: OPEN
PRODUCTION_RELEASE: HOLD
SYSTEM_REVIEW_REQUIRED: YES
NEXT_EXPECTED_STEP: SYSTEM_FINAL_FOUNDATION_REVIEW
```

## Browser and runtime evidence

Local, untracked evidence is stored under `D:\2Dto3D\.test-environment\evidence\SYS-DB-TEST-FOUNDATION-02C`:

- `frontend-test-desktop.png`
- `frontend-test-mobile.png`
- `browser-smoke-results.json`

The browser smoke uses a new isolated Chromium context and local synthetic customer credentials. It did not write a project or call a generation endpoint. The sole HTTP 500 was `GET /api/ai-studio/generations/history`; logs identify the cause as permission denied on `ai_generation_jobs`, and the effective `app_runtime` SELECT check is false. No runtime grant was added.

Additional API and rerun logs are stored under `D:\2Dto3D\.test-environment\reports\SYS-DB-TEST-FOUNDATION-02C`. They contain status/count evidence only, not passwords or JWTs.
