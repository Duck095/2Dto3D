# Admin3D and Catalog Completion Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Make the existing Admin3D mesh/color path actionable for the Owner and verify product onboarding with real browser, HTTP, and disposable PostgreSQL evidence.

**Architecture:** Keep the existing GLB snapshot, mesh-configuration revision, and material/color contracts. The verified PREP product already has a current structure snapshot; its selected available material has no linked colors, so the editor correctly disables color configuration. Improve the disabled-state recovery path without weakening validation or mutating databases.

**Tech Stack:** React 18, React Router, Three.js 0.170, Spring Boot 4.1, PostgreSQL 16, Flyway V32, Playwright 1.64.

**Spec:** User-provided `ADMIN3D-MESH-COLOR-AND-CATALOG-01` C2C brief (attachment; not checked into the repository).

## Global Constraints

- Baseline is commit `af7d109ab611e92e5b6528fa824ec4ed4cca0bfe`, tree `a97d93edf1c324bf97cd5b57458e097c6e10af9f`.
- Do not change persistent DB schema, grants, or migrations; V33 is denied.
- Do not mutate MAIN, persistent TEST, or restorecheck; use disposable PostgreSQL for acceptance.
- Do not call paid media providers or use production credentials.
- Preserve ADMIN authorization, snapshot/revision checks, material/color validation, and private 3MF handling.
- Do not commit, push, merge, or deploy before SYSTEM review.

## Review Focus

- Existing material has no linked colors: explain where the Admin can link catalog colors and how to refresh the mesh editor.
- Malformed/non-loopback browser origin: test-only CORS support must reject it and must not change production origins.
- Missing/stale snapshot, material, color, or revision: keep existing API validation and read-only/error states intact.
- Public GLB versus private 3MF: publish and customer delivery must never expose print-asset URLs.
- PREP catalog data and pricing state: report the existing contract; do not infer stock or add a pricing system.

---

### Task 1: Make the real-browser acceptance isolated and reproducible

**Files:**
- Modify: `2Dto3D_BE/src/main/java/com/exe/morphia3d/config/SecurityConfig.java`
- Modify: `2Dto3D_BE/src/test/java/com/exe/morphia3d/config/SecurityConfigCorsTest.java`
- Modify: `2Dto3D_BE/src/test/java/com/exe/morphia3d/controller/Admin3dRealE2ePostgresAcceptanceTest.java`

**Root cause:** The acceptance harness used fixed port 5173 and accepted any process listening there. When another Vite process owned that port, the test connected to the wrong app. A random port then failed the test profile's exact-origin CORS allowlist.

- [x] Reproduce the occupied-port failure and verify the failing Vite log.
- [x] Add a regression asserting an explicit ephemeral loopback origin is allowed only in the `test` profile.
- [x] Select a free frontend port, verify the child Vite process is alive, and pass the exact origin through `@DynamicPropertySource`.
- [x] Run the real-browser Admin3D E2E against disposable PostgreSQL 16.

**Acceptance:** Real ADMIN login, two primitive occurrences, material/color catalog management, default colors, one customizable mesh, save/reload, 3MF metadata, publish, customer color choice, and security-negative cases all pass.

### Task 2: Make the no-linked-colors state actionable

**Files:**
- Modify: `2Dto3D_FE/src/pages/admin/AdminProductMeshConfiguration.jsx`
- Modify: `2Dto3D_FE/playwright-e2e/admin-product-mesh-config.e2e.js`

**Root cause:** The sole PREP product has a valid structure snapshot and no mesh configuration. The catalog contains an AVAILABLE material and two independent colors, but the material has no linked colors. The editor correctly disables per-mesh color fields, but its current note does not tell the Owner to link colors in the existing Materials page.

- [x] Extend the browser regression to show an empty material palette and require an actionable Materials link.
- [x] Run the focused Playwright test and confirm it fails because the current remediation link is absent.
- [x] Replace the ambiguous “in stock” message with accurate linked-color guidance and a link to `/admin/materials`.
- [x] Run the focused Playwright test, affected frontend tests, and production build (535 frontend tests passed; one environment-file-dependent test could not run in the isolated worktree).

**Acceptance:** The Admin can add catalog colors, link them to the selected available material using existing UI, return to the product, reload resources, and configure mesh colors without changing JSON or SQL.

### Task 3: Review and close out

- [x] Audit FE, API, persistence, security, media, and current PREP catalog state.
- [x] Review changes for contract/security/data-integrity issues; fixed the mixed-profile CORS and Vite readiness findings.
- [x] Report actual versus unverified coverage, external-provider limitation, price contract, and deferred work.
- [x] Preserve the feature branch for SYSTEM review; do not merge or deploy.
