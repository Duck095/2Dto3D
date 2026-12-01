# Admin3D Publication and Media Completion Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Complete Admin3D private 3MF storage/metadata, local DEV image delivery, and storefront GLB color presentation without weakening publication, media provenance, or authorization guards.

**Architecture:** Keep the V32 schema and existing media lifecycle. Extend only the local DEV read path for product images, keep 3MF private and metadata-only in Admin, and use the existing Cloudinary raw/authenticated contract for production compatibility. Preserve the database-owned publication gate; do not add a local-provider exception.

**Tech Stack:** Java 17, Spring Boot, PostgreSQL V32, React 18, Three.js 0.170, Playwright.

**Spec:** Owner scope update `ADMIN3D-PUBLICATION-COMPLETION-07` (2026-11-30).

## Global Constraints

- Work only in the existing `codex/admin3d-mesh-color-catalog-01` feature worktree and Admin3D DEV ports 3002/8082/55434.
- Keep Flyway at V32; do not edit V1–V32, create V33, or change MAIN/TEST.
- Do not publish local media by bypassing database-owned provider, provenance, or revision validation.
- Keep GLB private delivery and 3MF authenticated raw delivery; never expose a 3MF URL to customers.
- Do not require equal GLB and 3MF mesh counts; preserve current 3MF format, size, archive, and security validation.
- Do not modify Order/Payment or variant architecture; do not implement multi-GLB posts, 3MF-to-mesh mapping, or printer integration.
- No commit, push, merge, or production deployment.

## Review Focus

- A 3MF with a different mesh count from its product GLB must still pass format/security validation.
- Local DEV image URLs must resolve only for an attached image of an ACTIVE product; draft and unrelated identities must return not found.
- 3MF metadata and bytes must remain inaccessible to unauthenticated/non-Admin callers.
- Publication must continue to reject non-Cloudinary product media under the existing V32 database contract.
- Customer mesh color choices must remain limited to exact GLB occurrence identities and saved allowed colors.

---

### Task 1: Verify private 3MF lifecycle and Cloudinary contract

**Files:**
- Review: `2Dto3D_BE/src/main/java/com/exe/morphia3d/service/MediaValidationService.java`
- Review: `2Dto3D_BE/src/main/java/com/exe/morphia3d/service/impl/LocalDevMediaStorageService.java`
- Review: `2Dto3D_BE/src/main/java/com/exe/morphia3d/service/impl/CloudinaryMediaStorageService.java`
- Modify tests: `2Dto3D_BE/src/test/java/com/exe/morphia3d/service/MediaValidationServiceTest.java`
- Modify E2E: `2Dto3D_FE/playwright-e2e/admin3d-real-e2e.e2e.js`

- [ ] Add a valid 3MF fixture with three model objects and exercise upload for a two-occurrence GLB.
- [ ] Verify the new check fails if code adds an equal-mesh-count requirement.
- [ ] Verify 3MF metadata remains Admin-only and the stored local bytes/checksum survive backend restart.
- [ ] Verify Cloudinary upload parameters use `raw`, `authenticated`, `.3mf`, no overwrite, and the Admin3D DEV asset folder; do not call Cloudinary.

### Task 2: Deliver local DEV images to published storefront products

**Files:**
- Create: `2Dto3D_BE/src/main/java/com/exe/morphia3d/controller/ProductImageDeliveryController.java`
- Create: `2Dto3D_BE/src/main/java/com/exe/morphia3d/service/ProductImageDeliveryService.java`
- Modify: `2Dto3D_BE/src/main/java/com/exe/morphia3d/service/MediaUrlResolver.java`
- Modify: `2Dto3D_BE/src/main/java/com/exe/morphia3d/service/impl/ProductServiceImpl.java`
- Modify tests: product media resolver, security, and controller/service tests
- Modify: `2Dto3D_FE/playwright-e2e/admin3d-local-storage.e2e.js`

- [ ] Add failing checks for local image URL generation and public delivery of an attached image only when its product is ACTIVE.
- [ ] Verify draft, mismatched product/media identity, non-image asset, and absent bytes do not deliver.
- [ ] Implement a bounded, content-typed local image read path without exposing storage paths or altering Cloudinary responses.
- [ ] Verify product cards/detail show the persisted local image and GLB/color viewer behavior remains intact.

### Task 3: Verify publication and customer customization gates

**Files:**
- Review: `2Dto3D_BE/src/main/resources/db/migration/V24__publish_private_glb_through_backend.sql` (read-only)
- Review/modify tests: `2Dto3D_BE/src/test/java/com/exe/morphia3d/controller/Admin3dRealE2ePostgresAcceptanceTest.java`
- Review/modify: `2Dto3D_FE/src/pages/ProductDetailPage.jsx` and `2Dto3D_FE/src/components/meshAppearance.js`
- Modify E2E assertions only if they expose a regression.

- [ ] Reproduce the publication result and preserve V32 checks for Cloudinary identity, private GLB, and attached public images.
- [ ] Verify the storefront loads the active GLB and each customer color selection changes only the exact customizable occurrence.
- [ ] Record the Cloudinary API-key `create` permission as an external configuration blocker if it remains denied; do not change account permissions or credentials in code.
- [ ] Run focused backend/frontend checks and the disposable real-browser acceptance suite; capture localhost:3002 smoke evidence only for supported DEV behavior.
