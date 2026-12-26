# APP 2.0 — Ark AI Rule Engineering Upgrade

## Status

Implementation branch: `feature/ark-ai-rule-engine-v2`

This document is the implementation contract for the APP 2.0 upgrade. It does not change the subscription repository or publish rules.

## Existing implementation found during audit

The current default branch already contains a partial Ark integration:

- `ArkResponsesClient.kt`: Responses API client, node-relationship analysis, rule-title merge audit, and quota blocking.
- `ArkApiKeyVault.kt`: Android Keystore-backed API-key encryption at rest.
- `MainActivity.kt`: Ark enable switch, API-key connection test, selected-node analysis, and user-confirmed recommendations.
- `GkdRuleCertification.kt`: online GKD documentation checks and basic rule/merged-subscription structural checks.
- `NodeValidator.kt`: snapshot-only target uniqueness and click-scope risk checks.
- `SnapshotParser.kt`: ZIP snapshot parsing, node hierarchy normalization, and screenshot extraction.

The existing Ark analysis is not yet a complete rule-engine workflow. In particular, it is focused on manually selected nodes and ancestor recommendations; the request payload currently sends text only, not the extracted screenshot. The current certification checks selector shape but does not execute the complete GKD selector grammar against the snapshot. These gaps must not be described as completed capabilities.

## Product goal

The user describes the desired target in plain language (for example, “click the X below the Tianyi Cloud Drive popup”). APP 2.0 should analyze the snapshot and screenshot, identify the target with evidence, generate a GKD rule, validate it locally, explain risks, and only then let the user approve staging and publication.

## Non-negotiable invariants

1. Preserve existing screens and working functions: snapshot import, visual node selection, coordinate mode, local rule export, staging, multi-app batching, title selection, GitHub upload, build monitoring, and published-rule confirmation.
2. Keep the dedicated subscription repository and upload target unchanged:
   - Repository: `yf9571341941-cmd/Personal-GKD-only-YF`
   - Incoming file: `incoming/gkd.json5`
   - Published file: `dist/gkd.json5`
   - Version file: `dist/gkd.version.json5`
   - Subscription ID: `957135`
3. Never modify the dedicated subscription repository as part of this APP upgrade.
4. User-uploaded rules remain highest priority. No AI action may delete, overwrite, silently rewrite, or weaken existing user rules.
5. Keep app ownership and rule-group isolation. Never merge rule groups across different package IDs.
6. Keep numeric subscription version semantics: increment exactly once only when the published rule payload changes; no-op builds do not increment; failed validation does not publish.
7. Keep staged rules until the published subscription is positively confirmed to contain every expected uploaded rule.
8. AI output is untrusted proposal data. It cannot approve itself, bypass local validation, or publish directly.
9. Distinguish four states in UI and logs: AI analysis complete, static structure verified, snapshot selector matched, and runtime execution verified. Never label a static check as real-device execution success.
10. API keys must never be embedded in source, APK constants, prompts, logs, or GitHub commits. Preserve Keystore encryption. Do not introduce a public unauthenticated proxy.

## Target architecture

- **Ark AI**: multimodal snapshot understanding, intent interpretation, target-node ranking, selector/rule proposal, diagnostics, and bounded repair suggestions.
- **Local validator**: authoritative parsing, package/activity/node provenance checks, selector evaluation against the imported snapshot, uniqueness checks, click-target ancestry checks, action/position checks, duplicate/conflict checks, and final merged-subscription invariants.
- **User confirmation**: required before staging and before any destructive or behavior-changing operation.
- **Existing publisher**: remains the only path to the dedicated subscription.

The current direct Responses API client and Keystore vault are the baseline. Any proxy architecture is a separate deployment/security decision and must not be faked by shipping a hard-coded endpoint or secret.

## Implementation phases

### P0 — Audit and baseline
- Map current Ark UI, request/response parsing, quota handling, certification, selector generation, staging, and publication paths.
- Identify and document existing tests and gaps.
- Capture baseline build/test status before behavior changes.

### P1 — Structured AI rule proposal
- Add a plain-language task input.
- Send bounded node-tree context and the extracted screenshot to the configured Ark Responses endpoint using documented multimodal input.
- Require strict JSON proposal fields: package ID, activity evidence, target node IDs, click target ID, selector, action, snapshot URL, evidence list, uncertainties, and explanation.
- Reject malformed, incomplete, out-of-snapshot, or ungrounded proposals.

### P2 — Authoritative local validation
- Implement or integrate a GKD-compatible selector parser/evaluator; do not substitute a home-grown bracket-balance check for selector execution.
- Evaluate candidate selectors against all normalized snapshot nodes.
- Require exactly one intended match unless the rule semantics explicitly support multiple matches and the user confirms them.
- Verify click target identity/ancestry, enabled/visible/clickable properties, bounds, action schema, Activity evidence, and package ownership.
- Coordinate rules must have a unique trigger anchor and user-selected coordinates; AI must never invent coordinates.
- Add regression fixtures for id/vid mismatch, duplicate X controls, missing bounds, hidden nodes, non-clickable text with clickable ancestors, wrong Activity, malformed selectors, and unsupported actions.

### P3 — Bounded AI repair loop
- Feed local validation errors and only the relevant snapshot evidence back to Ark.
- Limit repair attempts and request size; prevent loops and duplicate calls.
- Re-run the complete local validator after every repair.
- If repair cannot pass, block staging and explain the unresolved reason.
- Quota/rate-limit/auth/network errors must fail closed for AI-dependent steps and preserve local/manual workflows.

### P4 — End-to-end quality gate and runtime feedback
- Add explicit quality states and per-rule audit records.
- Preserve the existing official-doc check, but do not treat documentation reachability as proof of selector execution.
- Record publication confirmation separately from runtime execution.
- Add an optional runtime feedback import path (GKD logs or user-provided post-run snapshot/evidence) before claiming runtime success.

### P5 — UI integration, regression, and release
- Integrate the AI workflow into the existing screens without removing current manual controls.
- Add tests for all new parsers, proposal validation, selector matching, repair bounds, staging invariants, and publication protection.
- Run `gradle :app:testDebugUnitTest` and `gradle :app:assembleDebug` in CI.
- Produce an APK only from a successful build and attach the exact artifact from that run.
- Do not merge the feature branch into `main` or release it until regression tests pass.

## Acceptance criteria

- A plain-language request can produce a grounded candidate rule from a snapshot.
- The screenshot is actually sent as multimodal input when available; if absent, the UI explicitly reports reduced evidence.
- Every AI-proposed node ID must exist in the imported snapshot and belong to the correct package/activity context.
- The local selector engine executes the candidate selector against the snapshot and reports exact match count and matched node IDs.
- A wrong `id`/ `vid` attribute, wrong class, wrong Activity, ambiguous selector, or invalid action is caught before staging.
- A repaired rule must pass the same full validation again.
- No AI-generated rule can be staged or published solely because the model returned “valid” or a high confidence score.
- Existing user rules and subscription publication/version protections remain unchanged.
- The full existing unit-test suite and new regression suite pass.
- Runtime success is reported only when supported by actual runtime evidence.

## Current baseline notes

The current main branch includes the partial Ark client, Keystore vault, selected-node analysis, online documentation certification, and snapshot-only node validation. The audit confirms these are foundations to extend, not reasons to duplicate the integration. The current CI workflow runs unit tests and builds the Debug APK on pushes to main and pull requests targeting main.


## Official selector engine integration (GPL-3.0-only)

The feature branch now vendors the official `gkd-selector` Kotlin `commonMain` and `jvmMain` sources from upstream commit `301e7e0a2aeb6ede954dcb93dbf53e56ae45a57d` (package `@gkd-kit/selector 0.6.1`). The exact provenance and license are recorded in `gkd-selector/UPSTREAM.md` and `THIRD_PARTY_NOTICES.md`.

The Android app consumes the JVM target through the `:gkd-selector` module. The snapshot adapter uses stable normalized node IDs, preserves source child order, and maps `id` (resource ID) and `vid` independently. Unsupported snapshot attributes remain unavailable rather than being invented.

AI proposals now pass these independent gates before the existing confirmation flow:
1. Official selector syntax compilation.
2. Official GKD selector type validation with `createDefaultSelectorTypeModel()`.
3. Official selector execution starting from the exact semantic target node in the imported snapshot tree.
4. Exactly one semantic start node across the full snapshot, and it must be the AI-proposed target node. That unique start must resolve to exactly one action node whose ID equals the AI-proposed clickable target. The selector must therefore match the target content and resolve to the correct clickable node; matching a broad clickable ancestor alone is insufficient.

A successful snapshot match is not runtime proof. The UI must continue to report target-app execution as unverified until actual GKD runtime evidence is supplied. All original manual selection and publishing controls remain in place.


## Bounded AI repair

The validator now tries the AI-proposed selector first and accepts it only if the official GKD engine compiles it, validates its types, and uniquely matches the exact proposed clickable action node. If that fails, the app tries a locally generated selector that must pass the same engine gates.

If neither candidate passes, the app may request at most two repair attempts from Ark. Each repair receives the prior proposal as untrusted data, the local engine diagnostics, the original user intent, and the bounded snapshot node context. Repair requests do not resend screenshots or subscription credentials. Every returned proposal is parsed and fully revalidated from the beginning; there is no AI self-approval or bypass. Identity mismatches are not automatically repaired. Exhausted or unsuccessful attempts remain rejected and do not enter the confirmation/publishing path.

The validation result carries a separate `runtimeVerified` flag. It remains false until actual target-app/GKD runtime evidence is collected; selector compilation and snapshot matching never set it true.
