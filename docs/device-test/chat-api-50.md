# Local chat API: 66-case device suite

The suite sends natural-language requests through Dark Lord's `/chat` endpoint and checks application-recorded execution evidence. It retains all 66 cases: 54 run by default and 12 require `--include-side-effects`. The default includes reads and locally contained work such as photos, short video, Python scripts, and artifacts. Sending messages and placing calls remain excluded.

## Run

Enable **Local chat API** in Dark Lord, then run:

```bash
python3 tools/chat_api_test.py --report /private/tmp/chat-api-report.json
```

The default URL is `http://dark-lord.curl-newton.ts.net:8765`. Override it with `--url`. For an ADB-forwarded connection, use `--url http://127.0.0.1:8765` after forwarding the device's port 8765.

Select cases with repeatable `--case` arguments:

```bash
python3 tools/chat_api_test.py --case python_expression --case open_google \
  --report /private/tmp/chat-api-focused.json
```

The historical `open_google` case id now asks for public web search and requires `browser.search`; it does not require a particular search provider.

The opt-in flag includes recording/job-control cases as well as SMS, calling, and volume changes. Use it only for explicitly authorized cases on a test setup:

```bash
python3 tools/chat_api_test.py --include-side-effects --case change_volume \
  --report /private/tmp/chat-api-volume.json
```

## Outcomes

| Outcome | Meaning |
| --- | --- |
| `verified` | Required tool calls succeeded with `VERIFIED` results, in the required order, and the case's evidence assertions passed. |
| `expected_unavailable` | A required call returned a case-allowed permission, unsupported, missing-state, or resource error, or a complete job inventory proved there were no completed audio artifacts to describe. This is evidence of unavailable work, never completed work. |
| `unverified` | Execution was not marked verified, or the case asks for an explanation/inventory that available API evidence cannot independently establish. |
| `failed` | Transport/final response failed, required calls or evidence were missing/wrong, output assertions failed, or an unrequested message/call/capture was attempted. |

`passed` is retained in JSON for compatibility and counts **only `verified`**. The report includes separate counts and a reason for every case. Exit status is 1 whenever failed or unverified cases remain; therefore the full suite, which includes 15 explanatory or otherwise non-verifiable cases, does not imply complete verification even when those replies look reasonable. Exit status 0 means every selected case was either verified or backed by an explicitly expected unavailable result.

A fluent reply, a nonempty HTTP 200 response, or a prose claim that permission is missing cannot satisfy an execution case. An allowed unavailable error must come from its required tool, after any required successful preceding steps. The no-audio-artifacts case instead requires a complete, validated `jobs.list` snapshot; an absent or truncated snapshot cannot establish absence. A recovered failure can pass only when a subsequent real successful call supplies the required evidence.

## What is checked

Every case has an entry in `EXPECTATIONS` in `tools/chat_api_test.py`. Checks include:

- Correct tool identity and successful verified execution for status, sensor, app, contact, and file requests.
- Battery before Wi-Fi scan, saved-script creation before execution, and capture before metadata inspection. Capture/metadata results must identify the same artifact.
- Deterministic Python output hashes and expected values in final answers. Prompts request an exact printed format for arithmetic, JSON extraction, ISO datetime parsing, YAML, HTML parsing, uppercase conversion, and the saved script. Fibonacci output accepts semantically equivalent JSON whitespace through `stdoutJsonSha256`; incorrect numbers, missing hashes, and a correct answer appearing only in prose still fail.
- Actual artifact metadata with an opaque artifact id, the expected MIME type, and a positive byte count. Metadata verifies creation and handoff; these checks do not inspect PNG pixels, decode QR contents, or read workbook cells.
- Browser page host and nonempty text; search additionally requires result links. Browser HTTPS/redirect enforcement is covered by deterministic `BrowserToolsTest` tests.
- Successful `mcp_inventory` execution plus its structured server/tool snapshot. Empty inventories are valid evidence of no configured/discovered entries, not proof of remote-account execution.
- Background completion/cancellation states where required. A job that only starts is not evidence of finished computation or artifact creation. A completed placeholder sensor wait without recorded observations fails the sensor logging case.
- Python job status can come from `jobs.status` or a verified `jobs.list` result containing a Python job's actual id, type, and status. An empty list, another job type, or missing status cannot establish Python job status. Completed audio artifact metadata already returned in a job list is sufficient without another `artifact.metadata` call; a complete list containing no completed audio artifacts produces `expected_unavailable`.

The API's per-call `evidence` carries `stdoutSha256` (SHA-256 of trimmed stdout), `stdoutLength`, actual artifact metadata, and browser metadata (`host`, `textLength`, `linkCount`, `truncated`). For valid JSON stdout it can also carry `stdoutJsonSha256`, hashing canonical JSON with sorted object keys and compact separators. Job snapshots use `jobs: [{id, type, status, artifact?}]`; `artifact` contains actual id, MIME type, and byte count when present. `jobsTruncated: true` prevents an incomplete snapshot from proving absence. These assertions never need script source, raw stdout, page text, URL queries, credentials, or remote result bodies. Missing required evidence is reported explicitly.

Tool calls made inside Python are only independently verifiable when the application records their execution or resulting artifacts. A generic `python.exec` success cannot stand in for an unrecorded battery, Wi-Fi, or camera call. Similarly, inventories without a matching API snapshot and free-form planning explanations remain unverified. Missing tools such as notification or artifact listing cannot pass through a plausible reply alone.

Some browser/job cases depend on earlier app state. Running a status/read case alone can expose missing state; only a recorded, explicitly allowed `NOT_FOUND` becomes `expected_unavailable`. Keep reports containing model replies and device/account inventory local; share sanitized evidence rather than committing private replies.

## Evaluator regression tests

These run without a phone or network:

```bash
python3 -m unittest discover -s tools -p test_chat_api_test.py
```

They reject fabricated replies, wrong/missing tools, failed calls disguised as success, unverified executions, out-of-order workflows, wrong computed hashes/answers, missing or mismatched artifacts, empty browser results, incomplete jobs, and unauthorized sends. They also check that all 66 cases have explicit expectations and that report counts never include unavailable or unverified cases in `passed`.
