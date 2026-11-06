# Harness effectiveness validation

This review repaired six harness defects and tested the resulting Android build on the connected Samsung Galaxy Z Flip3 (`SM-F711U1`, Android 15, ADB serial `R5CRB0N64WH`). The configured model remained `gpt-4o-mini` throughout validation.

## Build and host checks

- Branch: `fix/harness-tool-effectiveness`, based on `0c5c335`.
- Debug APK SHA-256: `166a012370f826aabd79a0dc6c410181186449e3de8e802b25692cd27c766abb`.
- `./gradlew test :app:lintDebug :app:assembleDebug :app:assembleDebugAndroidTest --no-daemon --max-workers=2 --console=plain`: successful. Java 23 was selected through `JAVA_HOME`. The 122 generated test reports contain 670 test executions, zero failures/errors/skips; this count includes Android debug/release variants.
- `PYTHONDONTWRITEBYTECODE=1 python3 -m unittest discover -s tools -p 'test_*.py'`: 46 tests passed, including evaluator regressions, bounded Python error reporting, and the local HTTP fixture.
- Private build and Python logs: `/private/tmp/harness-final-validation.log`, `/private/tmp/harness-python-tests.log`. The evaluator's negative CLI regression deliberately prints a failed battery case; the enclosing unittest suite passes.

## Six findings and repairs

| Finding | Repair | Evidence |
| --- | --- | --- |
| Generic or empty phone schemas prevented useful calls. | A shared registry describes all 57 actual handlers and their required/optional inputs. Provider export preserves conditional constraints in descriptions while removing root keywords rejected by Responses. Unknown handlers are not invented. The local API no longer hides phone tools when a request mentions Python. | Contract and provider tests; real API schema acceptance; mixed battery/Python execution. |
| Catalog truncation made later MCP tools unreachable. | Discovery retains paginated catalogs independently of the model function budget. Scoped `tool_search` loads matches, supports paging and explicit unloading, and revalidates configuration/authorization. Inventory distinguishes discovered, loaded, and deferred tools. | Large-catalog, pagination, capacity, authorization and offline-server tests; real connected-server discovery. |
| A repeated tool failure ended the conversation. | Identical recoverable read failures allow at most two executions. Exhausted/unsafe repeats return structured errors to the model; alternative actions remain possible. Eight action rounds retain a final tool-disabled answer opportunity. | Recovery and effect-deduplication tests; failed web navigation followed by successful alternative navigation on the phone. |
| Tool history lost structure and call identity. | Native `function_call`/`function_call_output` records retain IDs, JSON arguments, success, typed payloads, error, recoverability and verification. Checkpoints/effect records preserve JSON, with legacy migration. | Provider/native-history, checkpoint migration and effect replay tests; live multi-step phone conversations. |
| Browser behavior contradicted its instructions. | Explicit `browser.search`, HTTPS query URLs, validated bounded redirects, body/time limits and useful HTTP errors. | Eleven browser tests plus live search, query navigation, page reading and 404 recovery. |
| Device tests accepted plausible replies as success. | All 66 cases have explicit expectations. Recorded execution, output hashes, actual artifact metadata, browser metadata and job status determine outcomes. Unavailable and unverified results never count as completed tasks. | Evaluator regressions reject fabricated replies, wrong/order-mismatched tools, wrong output, missing artifacts and forbidden actions. Full phone reports retain honest categories. |

## Issues found by phone testing

The first full-catalog calls failed with a real Responses HTTP 400 because root conditional schema keywords were unsupported. Compatible exports fixed this for phone and remote tools. Python-only calls had masked the problem because the old keyword filter omitted the phone catalog.

The initial 54-case run recorded 21 verified, 8 expected unavailable, 14 unverified and 11 failed cases. It exposed actionable errors beyond the initial review: Python exceptions were hidden, the advertised artifact workflow was unclear, XLSX output was rejected, equivalent Fibonacci JSON whitespace failed evaluation, job-list evidence was ignored, and an explicit SMS draft incorrectly selected the sender. The missing destination caused that sender attempt to fail before sending; no SMS was sent. Fixes now preserve bounded Python error details, explain the injected facade, accept XLSX MIME, compare canonical JSON, record real job snapshots, and enforce explicit draft-only constraints before tool dispatch or effect reservation.

An additional natural-language MCP check found a false denial after inventory reported 34 discovered tools and zero loaded tools. Inventory now explicitly reports deferred tools and `nextTool: tool_search`; provider guidance requires a task search before an availability answer, and the bounded denial correction covers the observed wording. Tool discovery alone does not prove account authorization.

The draft-only guard specifically covers a request containing “draft” and an explicit sending prohibition. It is not a general natural-language authorization system. It blocks write tools and Python/job bridges for that request; ordinary scoped authorization remains in force.

## Final phone validation

Final run results and cleanup are recorded below after validation completes.

## Evidence limits

Artifact evidence verifies a real nonempty artifact with the expected MIME type and ID. It does not inspect PNG pixels, QR contents or workbook cells. Planning/explanation cases require human review. Synthetic MCP transport tests verify large catalogs, typed calls and native responses; they do not prove access to an external account. Hardware permission failures and missing capabilities remain failures or explicitly expected unavailable outcomes, never successful work.

Raw phone reports stay in `/private/tmp` because replies and inventories can contain private information. This document contains only sanitized outcomes, tool identities and build/test evidence. No credentials, message contents, private endpoints, camera images or raw remote results are included.
