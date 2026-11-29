# AI Studio Final Completion — Approved Design Brief

**Source:** User authorization `SYS-AI-STUDIO-FINAL-COMPLETION-02` pasted on 2026-11-29.
**Scope:** Local Persistent TEST source implementation; Production remains HOLD.

## Product boundary

AI Studio designs and customizes models, runs preliminary printability checks, and stores a selected final design. Material choice for production, actual print dimensions, quantity, pricing, payment, inventory, and printer control remain outside AI Studio. Existing TEXT, IMAGE, MULTI, EDIT Reference, GPT Image v2 independent views, Meshy 7.1 generation, 2K textures, Viewer, conversation/history, owner isolation, versioning, and V28 controls must remain intact. Direct prompt-based geometry editing is deferred.

## User-visible operations

After a valid model artifact is stored, run a deduplicated asynchronous Meshy Analyze Printability operation without blocking the Viewer. Persist the result keyed to the exact model version and artifact hash. Display the five requested states and details; do not claim production printability.

Offer optional Edit Design, Color, and Split actions after generation. Opening a tool does not dispatch a provider request. Retexture supports a text prompt, a supported style image, and shop palette suggestions derived from existing material/color data; the owner confirms before dispatch. Split supports API modes (`auto`, `by_parts`, and `by_color` only when source eligibility is proven), previews parts, and preserves the assembly/source version. Repair is offered only after analysis recommends it and requires confirmation. Every successful operation creates a new version; prior versions and artifacts remain available.

The existing edit-from-reference workflow remains explicit. Geometry feedback must never be silently dropped and treated as direct editing. Finalization stores the chosen approved model version with its printability result and can be reopened from History; it does not create orders, payments, inventory deductions, or production commands.

## Provider/API contract findings

- Analyze Printability: `POST /openapi/v1/print/analyze`; free; accepts a supported task ID or GLB `model_url` (public HTTPS or data URI up to 100 MB). Result includes `healthy`, `warning`, `error`, or `unknown` and mesh metrics. Do not include print-size checks because AI Studio has no selected production dimensions/material/printer.
- Retexture: `POST /openapi/v1/retexture`; 10 credits at 2K/4K, 15 at 8K. Supports text, style image, or one-to-four multiview style images; accepts supported task IDs or model URL/data URI. Preserve source model and store output separately.
- Auto Split: `POST /openapi/v1/print/split`; 10 credits. Supports `auto`, `by_parts`, `by_color`; `keep_texture` is supported. `by_color` only works for Image/Multi-Image source tasks and uses the first source image. Split input requires a successful eligible Meshy task ID, Meshy 6/7 family, and up to 8M faces; the API does not document a model-URL input. Meshy task assets are retained for at most three days; expired task inputs must be rejected with an actionable limitation.
- Repair Printability: `POST /openapi/v1/print/repair`; 10 credits. It repairs topology/thin walls and strips textures; a separate Retexture operation is required to restore texture. It is not geometry-editing-by-prompt.
- Verified chains to implement: Generation→Analyze, Generation→Retexture, Generation→Split, Generation→Repair→Analyze, Retexture→Split while source task remains eligible, and Split→Retexture using the persisted GLB as a model URL/data URI. Other chains remain disabled unless documentation and test fixtures establish support.
- Meshy deletes generated assets after at most three days and signed URLs expire. Download and persist outputs immediately; never reuse a signed provider URL as a durable reference.

## Persistence and dispatch

Extend the existing pipeline job/version model rather than creating a parallel workflow. Existing V14 constraints currently permit only `REFERENCE_IMAGE` and `MODEL_MESH`, and model records lack operation type/final-selection/printability-result fields. If the implementation needs these fields, add one minimal forward Flyway migration after V28. Authoring a migration does not authorize running it against Persistent TEST/Main/Stable; execution remains a separate system review gate. Retain idempotency, owner-scoped composite relations, V28 fail-closed provider state, credit reservations for paid operations, exact provider task IDs, safe failure states, and output artifact hashes. Analyze is zero-credit and must not reserve a positive paid quota. Paid actions must require owner confirmation and a controlled eligible dispatch; unknown submission outcomes must not auto-retry.

## Acceptance

Offline tests cover API payloads/limits, automatic analysis idempotency, operation authorization/confirmations, chain eligibility, task retention and artifact limits, failed/unknown recovery, version/source preservation, owner isolation, quotas, admin visibility, and final selection. Browser tests cover viewer toolbar, all operation states, details, previews, History/reload, responsive layout, and the existing Viewer controls. No paid request is sent during implementation. Live acceptance will be one consolidated plan with one later budget approval.
