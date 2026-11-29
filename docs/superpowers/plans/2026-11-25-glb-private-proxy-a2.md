# GLB Private Proxy A2 Implementation Plan

**Goal:** Serve private Cloudinary GLBs through authorization-checked Backend routes without exposing provider URLs.

**Architecture:** Add a server-side delivery service that resolves a model by database ID, validates attached media metadata and status, obtains a short-lived Cloudinary URL for authenticated assets, then streams the response with bounded size and timeout. ADMIN draft preview and ACTIVE public delivery use separate lookup rules and routes; legacy public uploads are not treated as private.

**Tech Stack:** Java 17, Spring Boot MVC/Security, Cloudinary Java SDK, JUnit/MockMvc, existing React/Three.js client.

**Spec:** `SYS-GLB-PRIVATE-PROXY-A2-01` (user request in this conversation).

## Global Constraints

- No product asset, persistent database, migration, credential, or Cloudinary permission changes.
- Keep existing uncommitted changes intact.
- Draft preview is ADMIN-only; public delivery is limited to ACTIVE products.
- Reject legacy `raw/upload` assets on the private draft route.
- Stream GLB data; do not buffer the entire file.

## Review Focus

- Nonexistent IDs and unattached, wrong-kind, malformed, or non-Cloudinary media return safe errors.
- Drafts are denied to anonymous and USER callers; ACTIVE products remain public.
- Byte ranges, upstream length/type, provider errors, and timeout preserve safe HTTP semantics.
- Provider URLs and signatures never appear in API responses or logs.
- Legacy `raw/upload` draft assets do not enter the private preview path.

### Task 1: Delivery contract and authorization tests

**Files:** Add focused service/controller tests; modify no production code until RED is observed.

- [ ] Cover ADMIN draft access, USER/anonymous denial, ACTIVE public access, and legacy draft rejection.
- [ ] Cover GET/HEAD/Range, byte limits, provider errors, and cache headers.
- [ ] Run targeted tests and confirm expected failures.

### Task 2: Provider-backed streaming service

**Files:** Add focused GLB delivery service and response stream model; add repository fetch query if needed.

- [ ] Validate product and media identity from database only.
- [ ] Sign only `raw/authenticated` Cloudinary resources with a short expiry.
- [ ] Stream bounded bytes and honor valid Range/206; reject unsafe metadata and oversized responses.

### Task 3: Protected routes and public ACTIVE route

**Files:** Add ADMIN preview and public ACTIVE delivery controller routes; update security matchers and product DTO URL resolver.

- [ ] Return same-origin API model URLs for valid persisted assets.
- [ ] Apply private/no-store cache policy and safe 401/403/404/502 responses.

### Task 4: Verification

- [ ] Run focused Backend tests and `git diff --check`.
- [ ] Run browser Three.js/CORS test only if the existing browser test environment supports it; report otherwise.
- [ ] Verify no unrelated dirty changes were altered and no persistent services/assets were touched.
