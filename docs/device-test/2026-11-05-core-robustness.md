# Core robustness: device acceptance

Device: Samsung Galaxy Z Flip3 (SM-F711U1, adb `R5CRB0N64WH`), Android 15, debug build from
branch `fix/core-robustness`. Model: default `gpt-5` (no override saved in `model_settings`).
Local API reached through `adb forward tcp:8765 tcp:8765`.

## Automated suite (54 safe cases)

| Run | Build | Verified | Expected unavailable | Unverified | Failed |
|---|---|---|---|---|---|
| 2026-09-13 initial (historical reference, gpt-4o-mini, before harness fixes) | pre-WIP | 21 | 8 | 14 | 11 |
| 2026-11-05 first run (`2026-11-05-suite.json`) | `e0da9b3`^ before the environment fix | 24 | 9 | 15 | 6 |
| 2026-11-05 after the permission and error-text fixes | `f9cace5` | 29 | 6 | 15 | 4 |
| **2026-11-05 final** (`2026-11-05-final.json`) | `284d355` | **30** | **6** | **15** | **3** |

The plan asked for a pass count after each task (baseline, gpt5, no-grounding, single-path, lean).
USB debugging was unauthorized for the whole implementation, so those intermediate builds were never
measured on the phone; the first device run already contained Tasks 1–12. The September run is the
closest pre-change reference, on a different model.

A first attempt on 2026-11-05 failed every case in about 3 s with OpenAI `insufficient_quota`; the
account had no credits. That run is not counted. It did show that the app stays up and replies when
OpenAI refuses every request, and it led to the plain out-of-credits message (`f9cace5`).

The three failures left in the final run are `notifications`, `artifact_list` (the suite expects tools that do not exist)
and `open_google` (repeated searches). `take_video` failed in the `f9cace5` run because of the video race fixed in
`ae12617`, and passed in the final run. No crash, `FATAL EXCEPTION` or `ANR` was logged during any run.

### Failures in the first run and what they were

| Case | Cause | Status |
|---|---|---|
| `sensors`, `nfc_status` | All environment tools required location *and* contacts permission. Location is not granted on this phone, so sensors/NFC falsely returned `PERMISSION_REQUIRED`. | Fixed in `c18f959`; both verified on the phone. |
| `notifications`, `artifact_list` | The suite expects `notifications.read` and `artifact.list`; neither tool exists, before or after this branch. | Suite expectation; the replies were correct. |
| `apps` | One gpt-5 request exceeded the 90 s per-request limit during the full run (`SocketTimeoutException`). Rerun alone: verified, about 30 s. | Model latency. The owner now gets "OpenAI took too long to answer…" instead of the exception text. |
| `open_google` | gpt-5 ran 8 `browser.search` calls and hit the turn limit; the final answer was correct with real links. | Open: model behaviour, costs time and tokens. |

## Side-effect cases (owner approved in session)

`2026-11-05-side-effects.json` and, on the final build, `2026-11-05-final-side-effects.json`: both 4 verified,
2 expected unavailable, 1 unverified, 3 failed. The same three suite-only failures appear in both.

| Case | Result |
|---|---|
| `record_audio`, `jobs_audio_start` | Verified: 2 s WAV artifact (62 KB). |
| `jobs_video_start`, `jobs_sensor_cancel` | Verified. |
| `jobs_conflict` | Second recording refused with `DEVICE_BUSY`, as intended. |
| `jobs_audio_stop` | Job had already finished; `NOT_FOUND` with the correct artifact id. |
| `change_volume` | Tool ran; the suite cannot confirm the level. |
| `jobs_audio_status` | Suite failure only: the model answered correctly from `jobs.list` instead of `jobs.status`. |
| `jobs_python_start` | Suite failure only: the answer (3973) is correct; the stdout hash comparison failed. |
| `jobs_sensor_start` | The `sensor_log` job type was removed in Task 12. The model improvised with Python jobs and hit the turn limit. |
| SMS to the owner's number (run by hand) | Sent, and written to the system Sent box (`content://sms/sent`: `9172164897`, `Dark Lord API test`). |
| Call to the owner's number (run by hand) | No call placed: the agent has no call-placing tool (only the manual in-app dialer). It said so. |

## Per-task device checks run over adb

| Task | Check | Result |
|---|---|---|
| 1 | Post 5 notifications (`cmd notification post`) with the listener enabled; count model and tool calls for 25 s. | 0 `DarkLordOpenAI`, 0 `DarkLordTools`. Pass. |
| 2 | Agent-sent SMS appears in the system Sent box. | Pass. Inbound SMS needs the owner (test plan below). |
| 3 | Listening socket for 8765. | `::1` (loopback) only. Pass. |
| 3 | "Open http://192.168.1.1". | `browser.open` → `SCOPE_DENIED`. Pass. Note: the model then tried the address from `python.exec`, which is not blocked (it timed out). |
| 5 | Default model in use. | No saved override; requests succeed. Pass. |
| 7 | Suite after grounding removal. | Covered by the runs above; no reply was rewritten. |
| 9 | Recording, video and conflict cases. | Pass (side-effect table). |
| 10 | Install over existing data; startup pruning. | App data kept (42 artifact files, 36 MB files, 8.8 MB databases); no `DarkLordRetention` warning. Pass. |
| 11 | MCP inventory, `tool_search`, and a real call to the read-only `whoami` on the Helm test server. | Inventory READY with 34 tools; `whoami` returned "Dark Lord Test". Pass. |
| 12 | Full suite on the lean build. | Runs above. |
| All | `adb logcat -b crash`, `FATAL EXCEPTION`, `ANR in` after each run. | None for `com.fsaint.androidagent`. |

## Fixes made during device acceptance

| Commit | Problem seen on the phone | Fix | Evidence |
|---|---|---|---|
| `c18f959` | Sensors/NFC reported `PERMISSION_REQUIRED` without location permission. | Each environment tool checks only the permission it uses. | Unit tests; `sensors`, `nfc_status`, `usb_status`, `files` verified on the phone. |
| `f9cace5` | Out-of-credits and timeout replies showed raw OpenAI JSON or exception names. | Plain owner-facing sentences for exhausted credits, rate limits and timeouts. | `exhaustedOpenAiCreditsGetAPlainReply`, `modelRequestTimeoutGetsAPlainReply`. |
| `ae12617` | A 2 s background video job failed with "video stop failed": the stop raced the recorder's own duration limit. | `VideoStopHandoff`: a stop that arrives mid-limit waits for that clip. | Unit test fails with the wait removed; camera instrumented tests 3/3 on the phone; 2 s video job 4/4 completed. |
| `284d355` | `camera.stopVideo` handed the model an app-private file path and no artifact. | Direct recordings are stored as artifacts; the file is deleted. | Unit test; on the phone `camera.stopVideo` returned `artifact_…` (video/mp4, 943 KB). |

## Owner test plan

These need hands, a second phone, Telegram, or a reboot. Mark each Pass/Fail and note the time
the reply took. Keep the phone connected over USB if you want me to read the logs afterwards.

| # | Do this | Expect | Covers | Result |
|---|---|---|---|---|
| 1 | Phone open. Hold the side key, ask "What's my battery level?", release. | Spoken answer within ~20 s; the turn shows in the chat history. | Voice path (Tasks 6, 8) | |
| 2 | Phone folded. Same as 1 from the cover screen. | Same answer, spoken with the phone closed. | Voice on cover screen | |
| 3 | Hold the side key: "Take a photo and tell me what you see." Then, in a second press: "What color is the main object?" | First reply describes the photo; second answers about the same photo without a new capture. Both under ~60 s. | Photo budget, follow-up (Task 6) | |
| 4 | Telegram: "Take a photo and send it to me." | One photo arrives in *your* Telegram chat, the one just taken (not an older photo). | Photo pinned to the conversation (Task 4) | |
| 5 | Telegram: send "count to 3" and, right after, "what's 2+2". | Two replies, in that order. Then "what did I ask first?" is answered from history. | One conversation path, ordering (Task 8) | |
| 6 | From your phone (owner), text the Flip3 "STATUS". | A status reply by SMS. The text shows in Samsung Messages on the Flip3. | Owner command, inbox (Tasks 1, 2) | |
| 7 | From your phone, text the Flip3 "What's my battery level?" | An agent reply by SMS within ~60 s. Both messages show in Samsung Messages. | SMS conversation, inbox (Task 2) | |
| 8 | From a *different* phone (not the owner), text the Flip3 anything. | It shows in Samsung Messages. No reply is sent (current behaviour, pending your decision). | Non-owner SMS (Task 1, finding #6) | |
| 9 | Reboot the Flip3 and unlock it. | The Dark Lord runtime notification returns. A Telegram message is then answered. | Restart recovery (Tasks 8, 9) | |
| 10 | In Settings, change the model to something invalid (e.g. `gpt-nope`), send a Telegram message, then set it back to `gpt-5`. | Reply says the configured model is unavailable and to change it in Settings. After restoring, replies work. | Configurable model (Task 5) | |

After the checks, the log check is:
`adb logcat -d -b crash` (expect nothing for `com.fsaint.androidagent`).

## Open items

- Non-owner SMS is silent (no reply, no alert). Owner decision pending.
- MCP: full catalog kept with a 256-per-server bound instead of the 64/128 caps. Owner approved on 2026-11-06.
- `open_google`: gpt-5 repeats web searches until the turn limit.
- `python.exec` can reach private-network addresses that the browser blocks.
- The suite still expects two tools that do not exist (`notifications.read`, `artifact.list`) and the removed `sensor_log` job.
