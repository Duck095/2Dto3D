# AI Studio Conversation Lifecycle Implementation Plan

> **For agentic workers:** Implement in this shared workspace without committing. Follow TDD and the task ownership below. Do not dispatch additional subagents.

**Goal:** Make each meaningful AI Studio conversation a stable, owner-scoped Design Project with versioned drafts, reliable exit/save/restore, truthful history and completion, and a least-privilege legacy history read path.

**Architecture:** Preserve `DesignProject` identity and immutable pipeline/version records. Add append-only conversation revisions and revision-owned inputs, plus per-project working/saved revision pointers with optimistic concurrency and idempotent commands. Pin initial reference generation to an accepted conversation revision. Edit references only by selecting an eligible historical four-view set and creating four new outputs with immutable source and feedback lineage; never reuse prior outputs. Show history only for saved/completed conversations or conversations with active work. Keep legacy generation history available through narrowly projected, column-authorized reads.

**Tech Stack:** Java 17, Spring Boot, JPA/Hibernate, PostgreSQL 16, Flyway, React 18, React Router 7.18, Node test runner, Playwright.

**Spec:** `C:\Users\Duck\.codex\attachments\4a95a2b0-86ec-4676-b2d1-879cda7569f7\Văn bản đã dán.txt` and `C:\Users\Duck\.codex\attachments\91df84e3-c2aa-49af-bbfd-c1b782587395\Văn bản đã dán.txt`.

## Global Constraints

- TEST only: FE `127.0.0.1:3001`, BE `127.0.0.1:8081`, PostgreSQL `127.0.0.1:55433`.
- Do not call live GPT Image, Meshy, or Cloudinary; use controlled TEST fixtures/stubs.
- Do not touch PROD PREP, edit V1–V24, use a superuser runtime, or grant broad table privileges.
- Do not delete existing projects, versions, artifacts, or legacy generation history.
- Do not commit, push, merge, deploy, or write outside the requested workspace.
- Preserve unrelated dirty changes. Migration version selection must account for the existing untracked V24 and verified TEST Flyway history.
- Migration execution in Persistent TEST is allowed only after database/security review, disposable PostgreSQL migration PASS, Flyway/Hibernate validation, privilege and ownership/concurrency tests.

## Review Focus

- Concurrent save/retry with stale expected revision must return conflict and create no duplicate revision.
- A queued reference job must continue using its accepted revision after a later draft edit or discard.
- Discard must preserve prior saved revisions, approved artifacts, and active job references.
- Technical-only project creation must not expose an empty or unsaved project in history; active work remains resumable.
- Legacy history projections must work with column-only SELECT and must not select prompts, provider references, or artifact keys unnecessarily.

## File Ownership Map

- Backend conversation API/schema: `2Dto3D_BE/src/main/java/com/exe/morphia3d/design/**`, project controllers/entities/repositories, additive migration(s), and focused backend tests. One backend implementer owns this group.
- Legacy history access: `AiGenerationController`, `AiGenerationJobService`, repository/projection/entity as needed, additive privilege migration and focused ACL/security tests. Same backend owner, after the conversation schema task to avoid concurrent migration edits.
- Frontend lifecycle: `2Dto3D_FE/src/pages/AIStudioPage.jsx`, `AIStudioWorkspace.jsx`, `ai-studio.css`, AI Studio services/presentation helpers and their focused tests. A separate frontend implementer owns this group after API interfaces stabilize.
- Test-environment evidence and task reports: `docs/testing/`; coordinator only. Do not edit unrelated dirty files.

### Task 1: Versioned conversation draft contract

**Files:**
- Create: additive Flyway migration after the occupied V24 slot (candidate V25; verify TEST migration history and V24 ownership before choosing).
- Create: conversation revision, revision input, and state entities/repositories under `2Dto3D_BE/src/main/java/com/exe/morphia3d`.
- Modify: `DesignProjectController`, `DesignProjectService`, `DesignProjectHistory*`, project create/detail DTOs and focused controller/service tests.
- Modify: `DesignArtifactController` and focused tests only as required to restore immutable revision-owned input artifacts through the existing owner-scoped content route.
- Modify: `SecurityFilterChainIsolationTest` only to supply the new artifact-controller repository dependency in its test Spring context; preserve unrelated dirty changes.
- Test: new PostgreSQL integration tests for idempotency, optimistic conflicts, owner isolation, saved visibility, and legacy-project backfill.

**Interfaces:**
- Create `POST /api/ai-studio/projects` with explicit initial visibility intent while retaining the existing `Idempotency-Key` contract.
- Create owner-scoped `GET /api/ai-studio/projects/{projectId}/conversation` returning working revision, saved revision, input metadata, and visibility state.
- Create owner-scoped `PUT /api/ai-studio/projects/{projectId}/conversation` accepting the full draft, `expectedRevision`, `Idempotency-Key`, and `save` intent; exact retry returns the same revision, stale revision returns 409.
- Create owner-scoped `POST /api/ai-studio/projects/{projectId}/conversation/discard` accepting `expectedRevision`; it restores the working pointer to the saved revision and never deletes artifacts or queued work.
- Existing projects are backfilled as saved revision 1; new technical projects are hidden until saved/completed, except while backend work is active.

- [ ] Add failing service/HTTP tests for create-without-history, create-saved, update exact retry, stale revision conflict, owner denial, discard pointer restore, and legacy-project visibility.
- [ ] Run the focused backend tests on a disposable PostgreSQL database and verify each failure is behavior-specific.
- [ ] Implement append-only revisions, immutable revision inputs, pointer state, request fingerprinting, owner checks, and atomic project/revision updates.
- [ ] Run focused service and controller integration tests; verify project IDs remain stable and project history has at most one row per project.
- [ ] Add schema assertions for foreign keys, uniqueness, non-null/length constraints, and runtime column privileges; run Flyway and Hibernate validation on disposable PostgreSQL.

### Task 2: Pin pipeline work and completion to accepted revisions

**Files:**
- Create: additive migration after V25 (candidate V26) adding nullable `conversation_revision_id` foreign keys to reference sets/jobs as required for immutable worker pinning.
- Modify pipeline command/job/reference/model version entities and services under `2Dto3D_BE/src/main/java/com/exe/morphia3d/design` and `entity`.
- Modify pipeline status/history DTO mapping where needed.
- Test: pipeline command, worker, approval, and history integration tests.

**Interfaces:**
- Initial reference-generation request carries the expected conversation revision; the accepted job and reference version persist that revision ID. Every job requests `front`, `left`, `right`, and `back`; legacy `viewSlot` requests fail explicitly before reservation.
- Reference-set editing identifies the selected eligible source version and customer feedback. The new version links to that selected version through `parent_version_id`, uses a monotonic set version number, and pins the source version's immutable conversation revision.
- Worker reads only immutable revision-owned prompt/style/input rows and, for edits, the exact four canonical source images from the selected version. It verifies owner/project lineage, MIME, size, and SHA-256 before provider dispatch.
- Provider editing requests distinguish initial generation from reference-set editing and carry the selected source ID, ordered source images, source revision/design context, accumulated accepted feedback from the selected ancestor chain, customer feedback, and preservation instructions. No descendant or later branch context is included.
- All four outputs must be newly stored before `READY_FOR_REVIEW`; previous sets and approvals remain immutable. Historical single-slot jobs are held for explicit disposition and are never expanded, canceled, or deleted by the new worker.
- Model approval advances the saved pointer to the source revision of that accepted model and transitions completion through the existing state machine.
- Active-job status is derived from persisted pipeline rows; no client retry creates a second job for the same idempotency key/fingerprint.

- [x] Replace single-view regeneration and reuse behavior with explicit rejection plus full four-view initial generation and selected-source full-set editing; preserve immutable prior sets.
- [x] Add TEST_ONLY regression coverage for selected historical sources, source artifact ordering and integrity checks, feedback/context delivery, fresh outputs, idempotency, legacy-job quarantine, owner/project scope, and conversation revision pinning.
- [x] Run focused service/provider tests and the pipeline worker/migration integration class on disposable PostgreSQL; V26 validated by the existing class and remains unapplied to Persistent TEST.
- [x] Obtain independent backend/security/test-result review for Task 02A and address findings; final review passed with no must-fix findings. Visual quality and live-provider behavior remain unverified by design.

### Task 6: Task 02B pipeline safety and revision integrity

**Files:**
- Modify: `2Dto3D_BE/src/main/java/com/exe/morphia3d/design/DesignPipelineCommandService.java` only for expected-revision validation and monotonic saved-pointer behavior.
- Modify: focused PostgreSQL pipeline command, reference worker, and model worker tests under `2Dto3D_BE/src/test/java/com/exe/morphia3d/` for concurrency, saved-draft preservation, partial dispatch, and task-reference recovery.
- Modify: `DesignPipelineMigrationPostgresTest.java` and/or a focused migration test for an explicit V23 upgrade fixture, actual `app_runtime` login constraints, all conversation entity Hibernate validation, and V26 relationships.
- Add/update only deployment/runbook evidence for old-worker drain if an existing operational document is identified; no schema migration is presumed necessary.
- Do not modify V1–V26, frontend, GLB/V21, persistent database state, or unrelated dirty files.

**Interfaces and decisions:**
- A supplied `expectedRevision` validates the current working conversation revision for both initial generation and explicit historical-source editing. The explicit `sourceReferenceVersionId` remains pinned to its immutable historical source; it is never replaced by a newer source. A stale supplied token conflicts without enqueueing or reserving usage.
- For legacy clients that omit `expectedRevision`, preserve the existing compatibility behavior: pin the current working revision atomically at enqueue time. An explicit historical source remains exactly selected.
- Model approval may advance `savedRevision` to the accepted model's source only when the current saved pointer is null or older. Approval must never regress a newer saved pointer or discard a newer working draft.
- Preserve existing lock order unless PostgreSQL evidence demonstrates a deadlock or lost update. Database race claims require disposable PostgreSQL tests.
- Provider uncertainty must not trigger duplicate GPT Image submissions or release a reservation whose billing outcome is unknown. A returned Meshy task reference must be recoverable without resubmitting the model.
- Existing V26 trigger prevents old workers from claiming after migration but does not fence old workers already processing. Require a stop/drain/quiescence gate before applying V26 and starting revision-aware workers.
- V25/V26 remain unchanged unless direct evidence makes a migration change necessary and shared-database application state is proven safe. Do not run Persistent TEST/PROD PREP migrations or call live providers.

- [ ] Add PostgreSQL tests for stale expectedRevision on initial and historical-source edits, source pinning, saved revision 3 preserved when approving a model built from revision 2, and concurrent approval versus draft save.
- [ ] Add PostgreSQL lock/race evidence for discard versus enqueue, distinct-key concurrent generation, concurrent reference/model approvals, and worker claim versus project update; retain existing same-key retry and edit-versus-enqueue tests.
- [ ] Exercise GPT Image failure before dispatch, partial sequential dispatch/unknown outcome, worker restart, and artifact persistence failure; assert no incomplete publication and correct reservation hold/release behavior.
- [ ] Exercise Meshy accepted submission followed by task-reference persistence acknowledgement loss; prove restart resumes the same task without another submission.
- [ ] Verify V26 relationship constraints and project/owner integrity with positive and negative SQL through an actual `app_runtime` login on disposable PostgreSQL; assert grants remain least privilege.
- [ ] Run an explicit V23-to-latest upgrade with legacy rows, Flyway validate, and Hibernate `ddl-auto=validate` including conversation state/revision/input entities.
- [ ] Obtain independent backend/security/test-result QA for every changed production file and report all remaining unknowns without claiming real provider billing or visual quality.

### Task 3: Least-privilege legacy generation history

**Files:**
- Modify `2Dto3D_BE/src/main/java/com/exe/morphia3d/repository/AiGenerationJobRepository.java`, `service/AiGenerationJobService.java`, `controller/AiGenerationController.java`, and response projection/DTO types only as needed.
- Create `2Dto3D_BE/src/main/resources/db/migration/V27__legacy_ai_generation_history_read_privileges.sql` only after verifying V27 is the next free version; preserve V1–V26 and especially V22/V24 checksums.
- Test: focused disposable-PostgreSQL repository/service/controller/security tests using an actual `app_runtime` login, plus Flyway and Hibernate validation.

**Interfaces:**
- GET `/api/ai-studio/generations/history`, `/{id}`, and `/{id}/result` preserve existing response shape, pagination, ordering (`created_at DESC, generation_job_id DESC`), and owner-scoped 401/404 behavior.
- History/detail use scalar/interface or DTO projections with an owner predicate and no EntityGraph/full-entity fetch. Do not fetch `resultModel` or `retryOf` entities merely to obtain IDs. Use actual V9 column `retry_of`.
- History/detail may read only `generation_job_id,user_id,status,created_at,updated_at,finished_at,error_code,error_message,result_model_id,retry_of`. Result download uses a separate owner-scoped projection with status and `result_artifact_key` only as needed.
- V27 grants column SELECT only for the confirmed read fields; add `result_artifact_key` only if the result path requires it. Do not grant whole-table SELECT, writes, protected columns, or `ai_generation_sessions` access. Audit effective privileges including inherited and PUBLIC grants.
- Return GLB only when the job is `COMPLETED` and the artifact is valid. Never include internal artifact keys in history/detail responses.
- Legacy create/retry behavior fails closed under unavailable provider/read-only DB permissions; it must not return HTTP 500 because a full-entity read precedes readiness checks, enqueue a job, or call a provider. Keep the legacy worker disabled and preserve supported idempotency behavior.
- Preserve existing legacy history rows; do not introduce a new history system, mutate legacy workers, or touch stable V21.
- Verify baseline from available evidence only: SYSTEM reports main 55432 at V22, Persistent TEST 55433 at V23, source migrations through V26. Do not query either shared database. V24 belongs to GLB; V22 checksum is immutable.

- [x] Reproduce the history HTTP 500 from the current entity-fetch path on disposable PostgreSQL; record the SQL/ACL failure and confirm current full-entity query selects protected columns.
- [x] Add failing tests for history 200/empty/pagination/order/owner isolation/authentication, detail missing/cross-owner, result owner/status/artifact validation, response privacy, required/denied columns, and legacy mutation fail-closed behavior.
- [x] Verify V27 is unused in source; create V27 with only required column SELECT grants and no table-wide SELECT, writes, protected-column reads, or elevated membership.
- [x] Implement minimal owner-scoped projections for history/detail/result; preserve response serialization and pagination count semantics; move legacy create/retry readiness checks before any entity read requiring denied columns.
- [x] Verify the old entity-fetch SQL fails with intended `app_runtime` ACL; then run all focused tests as real `app_runtime` where applicable, verify protected-column denial and no legacy writes.
- [x] Apply V27 only to disposable PostgreSQL after V26, run Flyway validation, and Hibernate `validate`; verify no schema/API regression. Persistent TEST/PROD PREP remain untouched.
- [x] Obtain independent backend/security/test-results QA; code-scope checks passed with zero confirmed findings. Persistent migration remains on HOLD pending later environment gates.

### Task 4: Frontend conversation lifecycle and history

**Files:**
- Modify `AIStudioPage.jsx`, `AIStudioWorkspace.jsx`, `ai-studio.css`, `aiStudioService.js`, `projectHistoryPresentation.js`, `pipelinePresentation.js`, and `AIStudioPage.test.js`.
- Create focused navigation/lifecycle state helpers and tests where the existing page is too coupled for behavioral assertions; update existing AI Studio Playwright fixtures/specs instead of deleting stale assertions.
- Do not modify backend, migrations, stable runtime, shared databases, provider configuration, or files outside `2Dto3D_FE` and this plan's SDD artifacts.

**Interfaces:**
- Empty Studio creates no Design Project. First reference generation validates and prepares the conversation, obtains its stable project ID and revision, then enqueues using the same request snapshot and idempotency key on a safe retry.
- Use the current Design Project pipeline for new generation; retain legacy result/history reads only. Input modes TEXT, IMAGE, and MULTI retain their current preparation/validation behavior.
- Reference generation is always a complete four-view set. Editing sends the selected eligible `sourceReferenceVersionId`, `revisionFeedback`, and `expectedRevision`; no active single-view regeneration control and no non-null `viewSlot`. Respect backend eligibility and approval transitions; never auto-approve.
- Model generation requires an eligible approved reference set and pins the exact reference version. Keep the existing 3D viewer; only backend model approval plus project `COMPLETED` may show completion.
- Conversation state distinguishes empty, clean saved, local unsaved, persisted working draft, active pipeline, and completed. Restore does not mark dirty. Use React Router 7 `useBlocker` for all in-app exits and native `beforeunload` only for the browser warning.
- Exit actions are Continue, Save and exit, and Discard and exit. Save awaits backend revision/idempotency confirmation and history refresh before navigation; errors retain the draft. Discard is scoped to local state or the persisted working revision and must preserve saved/approved records and active jobs. Do not promise async save on tab close or use `sendBeacon`.
- Project history has one row per visible Design Project and uses backend state; technical-only unsaved projects are absent, active work is resumable. Restore owner-scoped conversation, timeline, pipeline, inputs through protected artifact routes, selected versions, and active polling without creating a generation or saving. Guard stale responses and clean up polling/object URLs.
- Reference version history keeps immutable four-view sets separate and allows selection only when the backend says the source is eligible. Completion refreshes conversation/history only after approval and must not overwrite a newer draft or imply print readiness.
- Legacy generations stay in a separately labeled section and never become fake Design Projects. Do not call legacy mutations or hide HTTP errors as empty history.
- Keep current branding and layout; support accessible keyboard/focus behavior and desktop/mobile. No unrelated redesign or dependency upgrades.

- [x] Add/adjust failing behavior tests for no project on empty, TEXT/IMAGE/MULTI preparation, persisted project ID/revision before enqueue, full-set editing payload/source eligibility, idempotent retry/double-click, approved-reference model gate, and manual-save/single-view control absence. Verify red failures before production changes.
- [x] Add/adjust failing interaction tests for clean vs dirty state, save/discard/continue, save failure and stale revision, route/back/new-chat/history selection, native `beforeunload`, restore modes/artifacts/active jobs, stale response suppression, polling/object URL cleanup, version separation, completion preserving a newer draft, and legacy success/error behavior. Replace stale source-text assertions with behavioral assertions.
- [x] Implement 04A → 04B → 04C in one frontend workstream. Remove only manual-save-only UI/copy/state/handlers; preserve validation, product/style/keychain inputs, viewer/layout, error feedback, image preparation, and required save-on-exit/pipeline persistence.
- [x] Run focused Node tests, Playwright AI Studio mock/controlled-fixture coverage, desktop and mobile browser checks, and the FE build. Report mock HTTP browser results separately from actual backend runtime acceptance; do not migrate Persistent TEST or invoke live providers.
- [x] Obtain independent, read-only frontend/security QA and test-results review of every changed frontend file; report 04A, 04B, and 04C separately with evidence and remaining findings.

### Task 5: TEST migration and end-to-end acceptance

**Files:**
- Create/update scoped evidence in `docs/testing/` only after tests and runtime checks.
- No production files beyond Tasks 1–4.

- [x] Verify TEST container/database/volume/port/marker and exact Flyway history; preserve PROD PREP untouched. Recovery preflight and Gate B evidence are recorded in `docs/testing/SYS-AI-STUDIO-CONVERSATION-05-RECOVERY-01.md`.
- [x] Apply only authorized additive migrations to Persistent TEST after all migration/security gates pass; run Flyway and Hibernate validation. Persistent TEST is V27; Flyway validate and runtime Hibernate startup validation passed.
- [x] Verify actual runtime grants (positive and negative) and confirm legacy history no longer returns 500. V24/V27 ACL checks passed and authenticated legacy history returned HTTP 200.
- [x] Exercise TEXT/IMAGE/MULTI save/restore, idempotent retry, stale update, owner denial, completion via TEST-only stubs, desktop/mobile exit behavior, and zero live provider calls. Authenticated browser acceptance and current test evidence are in the recovery report.
- [x] Exercise a persisted PENDING job across authenticated navigation, awaited page reload and re-entry; restart the TEST-only worker and verify four-view completion; obtain independent database/artifact review.
- [ ] Reconcile legacy Playwright lifecycle/Print Readiness fixture expectations and rerun that broader suite if included in the release scope.
- [x] Record browser evidence, commands, exit codes, limitations, PROD PREP impact, and live-provider count in the C2C report. Task05B is partial until active-job resume and fresh independent QA pass.

