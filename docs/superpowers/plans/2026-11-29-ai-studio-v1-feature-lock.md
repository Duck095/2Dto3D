# AI Studio V1 Advanced Feature Lock Plan

**Goal:** Freeze V1 to accepted generation, approval, history, viewer, and printability flows while disabling paid post-processing across UI, API, worker, and transport.

**Architecture:** Keep database schema and operation implementations intact. Add a default-off backend capability gate for RETEXTURE, SPLIT, and REPAIR; keep ANALYZE_PRINTABILITY enabled. Mirror the default-off setting in the Monorepo UI and verify existing operations cannot create jobs/reservations or submit Meshy requests.

**Tech Stack:** React/Vite, Java/Spring Boot, JUnit, Node test runner, existing V28 provider controls and V30 schema.

**Constraints:** No V31 or migration; no paid provider calls; no new model/reference assets; no Main/Stable changes; do not overwrite unrelated dirty work; no commit, push, merge, or deploy.

## Tasks

1. Add a default-off `app.design.model-operations.enabled` backend property and reject RETEXTURE/SPLIT/REPAIR before persistence or reservation. Keep Analyze available.
2. Add a worker guard for old unsubmitted advanced jobs and a transport submit guard; preserve read-only polling for existing provider task references so accounting can finish.
3. Hide advanced operation controls in the Monorepo AI Studio UI behind a default-off feature flag. Keep operation history visible and preserve core generation/approval controls.
4. Add focused regressions for default-off behavior, no job/reservation/POST, and Analyze remaining available; run focused tests and inspect effective TEST configuration, queue, and provider states.
5. Complete source/runtime/security/release-readiness audit and report V1 closeout recommendation with blockers separated from deferred features.
