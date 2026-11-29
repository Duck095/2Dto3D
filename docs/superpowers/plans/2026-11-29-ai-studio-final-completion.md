# AI Studio Final Completion Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Add durable, versioned Meshy post-processing and automatic printability analysis to AI Studio while preserving validated generation workflows.

**Architecture:** Extend the existing project/version/job pipeline, provider controls, and Admin views. Use typed provider adapters for Analyze, Retexture, Split, and Repair; store results and outputs by source/output model version and hash. Add one forward migration only for demonstrated schema gaps; do not execute migrations or call paid APIs in this task.

**Tech Stack:** Java 17, Spring Boot, PostgreSQL/Flyway, React/Vite, Three.js, Node built-in tests, Playwright.

**Spec:** `docs/superpowers/specs/2026-11-29-ai-studio-final-completion.md`

## Global Constraints

- Work only in `D:\2Dto3D\2Dto3D_Monorepo` and preserve pre-existing working-tree changes.
- Keep Production HOLD; do not commit, push, merge, deploy, or run a migration against any database.
- Send no paid Meshy/GPT Image request and do not create a model for testing.
- Keep model/reference artifacts, conversation, history, and owner isolation intact.
- Do not put manufacturing material, actual print size, quantity, price, payment, inventory, or printer controls in AI Studio.
- Keep geometry editing by prompt deferred; use provider-documented capabilities and explicit eligibility checks.

## Review Focus

- Same artifact reopening or worker recovery must not enqueue duplicate free analysis or paid operations.
- Expired Meshy task references, unsupported chains, oversized GLBs, and unsupported source modes must fail closed before POST.
- Provider submit timeout/unknown must retain UNKNOWN and must not auto-retry.
- Failed/canceled child versions must not displace the source model selected by the owner.
- Automatic free analysis must remain separately controllable from paid Meshy generation/operations and must not release unrelated queued work.

---

### Task 1: Provider contracts and artifact eligibility

**Files:** Meshy transport interfaces and tests in `2Dto3D_BE/src/main/java/com/exe/morphia3d/design/` and `2Dto3D_BE/src/test/java/com/exe/morphia3d/design/`.

**Interfaces:** Typed create/status/result contracts for Analyze, Retexture, Split, and Repair; requests include idempotency, exact source version/hash, source task reference where supported, and normalized operation options. A shared eligibility policy rejects unsupported source types, expired task references, invalid image/prompt limits, and artifacts exceeding provider limits before dispatch.

- [ ] Add fixture-backed contract tests for each endpoint, including no-call cases for unsupported/expired inputs.
- [ ] Verify RED, then implement typed transports using Meshy payloads exactly as documented.
- [ ] Verify GREEN without external Meshy credentials or network calls.

### Task 2: Durable operation lineage, quotas, worker, and automatic analysis

**Files:** Existing pipeline entities/services/repositories/controllers, Admin state service, one new migration after V28, and related tests.

**Interfaces:** Existing owner-scoped job/version APIs expose operation stage/status. New operation command is `POST /ai-studio/projects/{projectId}/models/{sourceModelVersionId}/operations` with `{operationType,idempotencyKey,instructions,options}`; response identifies existing/new job and candidate version. Automatic analysis starts once for a valid artifact/hash. Analysis is free; Retexture/Split/Repair reserve 10 credits each. Unknown paid submissions are never retried automatically.

- [ ] Add tests for migration-required schema fields and migration behavior on isolated test DB only.
- [ ] Add tests for automatic analysis dedupe, model/hash association, paid reservation settlement/release, owner isolation, dispatch gates, failure/unknown handling, and chain/retention eligibility.
- [ ] Implement persistence, lifecycle, Admin operation visibility, and fail-closed workers.
- [ ] Add final-design selection/read API bound to the chosen approved version and its exact printability evidence.

### Task 3: AI Studio customization and printability UI

**Files:** `2Dto3D_FE/src/pages/AIStudioWorkspace.jsx`, `AIStudioPage.jsx`, `aiStudioService.js`, presentation helpers, CSS, and their tests.

**Interfaces:** Consume the operation/pipeline contract from Task 2. Render the three optional toolbar actions, auto-analysis status/details, Retexture prompt/palette/style-image confirmation, Split mode/input eligibility/parts preview, Repair confirmation, version compare/rollback, and Finalize Design.

- [ ] Write component/service tests for pending, healthy, warning, error, unknown, failed, paid confirmation, ineligible input, and History reload states.
- [ ] Implement accessible UI without changing the validated Viewer controls or adding production manufacturing fields.
- [ ] Verify frontend tests and production build.

### Task 4: Operation-chain and Admin integration regression

**Files:** Backend integration tests and `2Dto3D_FE/playwright-e2e/ai-studio-project-workflow.e2e.js` or a focused adjacent E2E.

- [ ] Cover only documented chains: generation→analysis/retexture/split/repair→analysis, retexture→split while eligible, and split→retexture through persisted model data.
- [ ] Assert source artifacts/versions remain unchanged, jobs are deduplicated, owner isolation holds, and Admin reports task ID, actual credits, reservation, failure, and gate state.
- [ ] Run browser integration against local TEST services after schema prerequisites are reviewed; make no paid provider call.

### Task 5: Consolidated verification and live budget proposal

- [ ] Run scoped Backend/Frontend tests and build, then the focused browser regression once.
- [ ] Review diff against the initial dirty baseline and report only this task's changes.
- [ ] Report migration file status as authored/not executed, exact TEST runtime/database state, and Production HOLD.
- [ ] Prepare one live acceptance budget and test sequence; stop before any paid request.
