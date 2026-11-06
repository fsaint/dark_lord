# Harness effectiveness

Repair all six findings from the harness review and validate the installed Android build on the Samsung SM-F711U1. Preserve owner/principal authorization, cancellation, saved conversations and effect deduplication. A model upgrade alone is not a fix.

## Tool contracts and discovery

Every registered phone handler must have an explicit purpose and complete argument schema matching its implementation, including optional settings. Generate model tools from a shared registry rather than generic empty schemas. Test registry coverage against actual application registrations. Unknown resources must not be advertised with a fabricated contract.

Keep MCP discovery independent of the model's 128-function request budget. Traverse paginated server catalogs with bounded transport safety and explicit truncation notices. Add scoped search and loading of deferred tools so tools beyond the old 64/server and combined 128 limits remain reachable. Search results identify purpose and required inputs; load selected definitions into subsequent model turns. Preserve loaded definitions during a conversation, and recheck authorization/configuration on execution. Inventory must distinguish discovered and currently callable tools. No arbitrary catalog prefix may make later tools permanently unreachable.

## Conversation execution

Preserve Responses function call IDs and send function calls and structured function_call_output items in subsequent model requests. Include success, payload, error, recoverable and verification in result JSON. Preserve typed MCP arguments and deterministically support older saved transcripts without call IDs. Do not flatten structured payloads to JVM collection strings where JSON values are available.

Allow at most two executions of an identical recoverable, read-only failed call; after exhaustion return a structured nonrecoverable result to the model so it can choose another tool or explain. Never automatically retry a potentially side-effecting call with unknown outcome. Keep execution within the existing overall turn budget; a final answer opportunity must remain after budget exhaustion. Preserve effect keys and cancellation behavior.

## Web and evaluation

Provide an explicit browser search operation and support query URLs and bounded HTTPS redirects in browser.open. Validate every redirect, reject embedded credentials and non-HTTPS destinations, enforce time/body limits, and return actionable HTTP/network failures. Search uses a public HTTPS search endpoint; no new credential requirement.

Replace reply-only success in the device suite with per-case assertions against recorded execution and returned evidence. Separate verified completion, expected unavailable/permission outcomes, unverified explanatory cases, and failures. Never count unsupported execution as successful task completion. Add regression tests proving fluent fabricated replies and wrong/missing tool calls fail. Cover multi-step ordering, Python computed outputs and artifacts where recorded evidence permits. Keep sending messages and placing calls excluded from default runs.

Device-discovered recovery requirements: preserve bounded Python exception type/message and partial stdout so the model can correct scripts; explicitly describe the injected facade and BytesIO artifact handoff; accept XLSX artifacts supported by the existing openpyxl workflow. Successful script execution without stdout or artifacts must explain that no output was produced. Distinguish starting media jobs from completing requested media, and verify terminal job results before claiming completion. Semantic evidence includes raw-output and canonical-JSON hashes (no raw private stdout), and bounded sanitized job snapshots; equivalent JSON whitespace and status obtained through jobs.list must not become false failures.

## Acceptance

- Focused unit tests first demonstrate each reviewed failure and pass with the repairs; broader JVM/app tests and lint pass.
- Install the current debug APK on the connected Samsung; record build identity, device identity, commands and JSON evidence.
- Run the default device suite with honest outcome categories, plus focused natural-language tasks covering parameterized tools, browser search/query navigation, Python composition and MCP discovery/execution where configured.
- Exercise large-catalog discovery and transient-failure recovery deterministically in automated tests; do not claim synthetic fixtures prove live external account access.
- Document any external limitation with observed evidence. No sensitive messages, credentials or private tool payloads in committed reports.

## Defaults

Retain the configured gpt-4o-mini model and eight action-round budget plus one tool-disabled final model response (reported as nine turns when exhausted) during repair to isolate harness effects. Phone-only tasks work when MCP servers are unavailable. This specification and implementation are authorized by the request to spec, fix all findings, and test on the phone.

## Device-test follow-up: explicit draft-only requests

A request containing “draft” and an explicit “do not send”, “don't send”, or “without sending” constraint must present only read-only phone/MCP tools plus discovery. The harness must reject every non-read-only selection before dispatch or effect reservation, including Python and background-job bridges, and guide the model to return the draft as its final reply. Read-only retrieval remains available. Requests to draft and send without an explicit sending prohibition retain their existing authorization behavior. This is a bounded drafting constraint, not a general natural-language authorization system.

## Device-test follow-up: discovery is not access verification

Successful MCP inventory/search verifies only the catalog; it does not verify account access. Mark discovery output with that scope and require a successful, verified non-discovery tool result before accepting the observed affirmative account-access verification claims. Apply one bounded corrective model pass directing a relevant authorized read-only probe; never automatically execute an account tool. If no suitable probe is available or permitted, report access as unverified. This guard covers common access-claim wording and is not a general semantic verifier.
