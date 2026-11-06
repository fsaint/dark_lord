# Harness Effectiveness Implementation Plan

> **For agentic workers:** Use superpowers:subagent-driven-development for independent tasks, then integrated review and phone validation.

**Goal:** Repair all six reviewed tool-selection/execution/evaluation defects.
**Architecture:** Explicit phone contracts, scoped deferred MCP tools, native tool transcript and bounded recovery, bounded HTTPS browser and semantic device evaluation.
**Tech stack:** Kotlin, Responses API, MCP, Android, Python test runner.
**Spec:** docs/superpowers/specs/2026-09-13-harness-effectiveness-design.md

## Constraints

Keep authorization and effect deduplication below the model. Preserve older saved transcripts. Do not send messages or place calls as validation. Use the connected Samsung and install the final debug build. Retain the existing model during comparison.

## Tasks

- [x] 1. Phone contracts: add explicit registry, cover every registered handler and required/optional arguments; add failing contract tests, implement, run focused tests. Provider wiring is integrated by root.
- [x] 2. MCP discovery: remove catalog-prefix reachability failures, add scoped deferred search/loading and tests for late tools, pagination, authorization and capacity. Coordinate harness interfaces with root.
- [x] 3. Browser: add explicit search, HTTPS query and redirect handling with focused failure/security tests.
- [x] 4. Transcript and recovery: failing tests for native tool records/IDs and recoverable retry; implement backward-compatible transcript fields, JSON outputs and retry budget; run runtime/storage tests.
- [x] 5. Evaluation: add per-case semantic or evidence predicates and honest unverified/unavailable categories, runner tests, focused regressions.
- [ ] 6. Integrate and review: inspect all changes against spec, run test and lint, build/install, exercise phone suite and focused checks, record sanitized evidence and resolve failures.

## Coordination

Phone registry and browser implementations can proceed independently. Root owns OpenAiResponsesProvider and ConversationHarness; MCP implementation should expose discovery helpers/extensions and coordinate any harness edits. Evaluation is independent of Kotlin except for evidence schema, which must be agreed before changing it.

## Progress

Initial state: clean master at 0c5c335; Samsung R5CRB0N64WH connected via ADB. No prior fixes in current tree. Working branch fix/harness-tool-effectiveness.

Implementation progress: tasks 1–5 implemented; integrated review repaired offline MCP repeated discovery, replayed search activation, native payload persistence and accurate final-response turn counting. Regression tests were observed failing before fixes. Full `gradlew test` succeeded in `/private/tmp/harness-all-tests.log`; APK assembly and lint succeeded in `/private/tmp/harness-apk-build.log`. Python evaluator has 27 passing regression tests. Installed APK initially had SHA256 `0bec4ac3c4672abb6aa817609e081e70cf96f48e9a791addb4f7117e67f23624`; phone registration instrumentation passed (1 test, all 57 handlers).

Phone testing: development API initially disabled, temporarily enabled in `local_chat_api` preferences; restore disabled after validation. Private Tailscale address unreachable; USB `adb forward tcp:18765 tcp:8765` works after application restart. First focused live report `/private/tmp/harness-phone-focused.json`: Python computation verified, three full-catalog requests rejected by Responses because top-level `anyOf` is forbidden. Agent phone_contracts is implementing a compatible schema export which keeps canonical constraints and puts their description in model metadata. Root also removed the local API's keyword-based Python-only catalog filter, which hid phone tools from mixed tasks. These changes require new full checks, APK build/install and focused rerun, then default 54-request phone suite.

Remaining: finish schema export wiring for phone and MCP definitions; ensure generic regression and live API acceptance; run final default phone suite and investigate actual failures; obtain focused parameterized browser/native transcript/Python composition/MCP observations; document sanitized evidence and restore API setting. Do not claim completion from host tests alone.

Further progress: schema export compatibility fixed for both phone/MCP; `/private/tmp/harness-schema-validation.log` full tests/lint/APKs succeeded. Installed build `622e3ef4d679ac12478c41ba312dd4dc67c9e8c33141a5ccb375841b9e2b7cbb`; focused phone4/4 verified (`harness-phone-focused-v2.json`). Default54 completed (`harness-phone-default.json`):21 verified,8 expected unavailable,14 unverified,11 failed. READY MCP server has34 tools. No SMS was sent: draft test wrongly selected sms.reply but missing inputs yielded NOT_FOUND before sending. Followups implemented with regression evidence: explicit draft-only write gate; legacy pipe checkpoint output pairing; Python exception details/empty-output notice/facade guidance; canonical JSON hashes and safe jobs.list evidence (fix Fibonacci whitespace and valid list-based status); XLSX MIME acceptance; media completion instructions/evidence. Current full build/test/lint handle log `/private/tmp/harness-final-validation.log` (exec cell102). Python suite46 tests passed including localHTTP fixture; draft-only/evidence corrections passed full Gradle before final XLSX/media additions.

Remaining now: inspect terminal final-validation result, install new APK/test APK, rerun focused failures (`python_image`, `python_excel`, `fibonacci`, `sms_draft`, `take_video`, `jobs_python_status`, `jobs_artifact_metadata`) plus four smoke cases; run `/private/tmp/harness-phone-scenarios.py` for mixed hardware/Python, query URL, alternate-page recovery, live MCP discovery. Rerun final default suite as justified by changed prompt/enforcement/evidence. Report remaining observed non-harness capability limitations honestly (aggregate environment permission gate blocks NFC/sensors, notifications.read and artifact.list not registered). Cleanup: local API originally disabled; temporary generated test pyc untracked. Preserve private reports in /private/tmp; commit only sanitized validation evidence. No goal completion until final phone evidence is reviewed.
