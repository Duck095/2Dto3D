# Admin runtime completion plan

## Objective

Prepare a reviewable local release candidate for the Render Admin runtime failures, preserving all production state and least-privilege boundaries.

## Evidence and working diagnosis

- Render services currently report the API, web, and PostgreSQL services as available/live; API and web are configured on `main` with auto-deploy disabled. Latest API deploy event succeeded at 2026-12-02 08:54:20 UTC.
- Render API logs contain three PostgreSQL `permission denied for table task_submissions` failures while executing `TaskRepository.findAcceptancePage`, which orders submitted tasks by a subquery over `task_submissions`.
- Migration V20 grants `app_runtime` read access to `tasks` but omits `task_submissions`. The schema is created in V4. No later migration grants this access.
- Render request logs have no matching 403 for `/api/admin/products`; therefore the reported product-creation 403 has no corroborating request evidence yet.
- Render PostgreSQL read-only query access is blocked by its current IP allowlist; do not modify the allowlist. The Docker Desktop engine is currently unavailable locally.
- FE product creation uses the documented multipart contract and preserves an unknown-outcome warning when no trustworthy mutation response is received. Backend Cloudinary operations may outlive the FE's default HTTP timeout; no retry or public-asset change is in scope.

## Steps

1. Verify current Render API/web deployment commit, database availability, and relevant logs without exposing environment values or mutating services.
2. Inspect JWT authority loading, product endpoint authorization, multipart limits, Cloudinary behavior, feature gates, and existing Admin route coverage. Keep the unknown-outcome warning intact.
3. Add a PostgreSQL privilege regression assertion for the missing runtime read path and an Admin acceptance-queue API regression. Run the failing test first against a disposable PostgreSQL instance.
4. Add one forward-only Flyway migration granting only the runtime read privilege required by existing task APIs; keep all write capabilities and ADMIN HTTP authorization unchanged.
5. Run migration validation, privilege/authorization tests, Admin product contract tests, and targeted FE/BE regression suites in local/test only.
6. Inventory exposed Admin features and report verified findings separately from evidence still requiring Owner/browser/DB access. Prepare a single read-only SQL evidence bundle if the production DB remains inaccessible.

## Safety boundaries

- No Render database writes, migration application, env changes, role/account updates, product/media deletion, upload retry, push, merge, or redeploy.
- Never broaden DB rights beyond the tested minimum or bypass Admin authorization.
- Keep GLB/3MF delivery authenticated and leave image delivery semantics unchanged.
- Preserve existing ADMIN users and the duplicate-prevention/unknown-outcome behavior.

## Completion evidence

- Local tests demonstrate the relevant Admin endpoint and privilege boundary against disposable PostgreSQL.
- Render deployment and runtime status are identified with commit/event/log evidence.
- Production-only unknowns (request-specific 403, draft/asset presence, applied migration status, Cloudinary state) are explicitly marked unresolved unless read-only evidence becomes available.
