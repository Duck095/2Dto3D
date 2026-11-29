# Independent Visual QA — Task 05 Recovery

**Reviewers:** Evidence Collector and Backend QA agents (read-only)  
**Scope:** Initial and authenticated desktop/mobile screenshots; active-job DB lineage and TEST artifact hashes.

Evidence reviewed:

- `D:\2Dto3D\.test-environment\logs\task05-recovery-desktop-initial.png`
- `D:\2Dto3D\.test-environment\logs\task05-recovery-mobile-initial.png`

Findings:

- Desktop 1280×720 shows AI Studio, input panel, preview welcome state and history panel in a three-column layout. History prompts the visitor to sign in. Product choices continue below the captured viewport.
- Mobile 390×844 uses a single-column layout and exposes “Mở bảng ý tưởng”. The six progress steps fit in two columns, but helper text is ellipsized. The preview welcome state continues below the captured viewport.
- The screenshot review does not cover authentication, generated results, project history content, active jobs, model viewer, or exit dialogs.
- Separate Playwright failure context showed reset leaving the expanded reference dialog visible and legacy tests expecting removed manual-save UI. These need investigation/update; screenshot review does not establish a production defect.

**Result:** Visual QA is partial. Task05B independent acceptance is incomplete until authenticated generated/history/exit states are inspected.

## Authenticated follow-up (implementation inspection, not independent review)

After a TEST-only stub run generated a geometry-bearing triangle fixture, the authenticated desktop and mobile screenshots were captured and inspected during implementation:

- `D:\2Dto3D\.test-environment\logs\task05-recovery-desktop-authenticated.png`
- `D:\2Dto3D\.test-environment\logs\task05-recovery-mobile-authenticated.png`

Observations:

- The mobile `3D` badge no longer overlaps the backend-verification badge; presentation mode hides both duplicate/disabled overlays. Viewer instructions have higher contrast when shown in interactive mode.
- The authenticated mobile page remains in one column with no visible horizontal overflow. The history, reference versions, model version and timeline are present.
- The rendered triangle is only a parsing/delivery fixture and is not representative model artwork. The screenshot also shows the existing `DIMENSION_EVIDENCE_MISSING` print-readiness state; this fixture has no production dimension evidence.
- The independent reviewer later confirmed no badge overlap, readable badges, no obvious mobile horizontal overflow, and the expected test triangle. The reviewer noted that desktop panel contents appear cut off at the screenshot's scroll position and that a screenshot cannot prove whether scrolling works.
- A fresh authenticated browser check verified both desktop `.ai-studio__input-panel` and `.ai-studio__history-panel` have scrollable overflow and can reach their content bottoms. This resolves the apparent screenshot clipping for those two panels.
- Independent active-job review verified project `866f039b-8bb1-44d3-aaef-da7fd72ec957`, job `d85da41f-5e53-4b3d-bad3-8499d84a268a` completed after the worker-enabled TEST restart. The job and linked reference share conversation revision `0b2e9b66-fd60-4a96-bb7e-6e4b6b558b15`; the READY_FOR_REVIEW reference has four rows (`back`, `front`, `right`, `left`), and all four 70-byte TEST artifacts match their DB SHA-256 values.
- Paused/worker runtime timestamps place the queued job creation before the worker-enabled restart and its completion/artifact writes immediately after startup. The logs do not record a per-job claim event, so the exact claim transition was inferred from persisted state and timing.
- The updated browser harness awaits the reload's `/pipeline` response and verifies the same PENDING job via API after navigation, reload, and re-entry. It uses a generic visible “Đang chờ” assertion; the exact job ID is asserted against the authenticated API response. The independent reviewer did not inspect browser trace/stdout.

**Updated result:** Independent screenshot and database/artifact review passed for the tested generated/history/mobile states and active-job restart. Limits: no independent browser trace, no per-job worker-claim log, no live-provider calls, and the triangle is only a TEST parsing/delivery fixture. The broader Playwright Print Readiness failures and missing `checkoutSafety` environment input are recorded separately in the main recovery report.
