<p align="center">
  <img src="dark_lord.png" alt="Dark Lord" width="160">
</p>

# Android Agent

Android Agent is a sideloaded, no-root Kotlin prototype that turns a dedicated Android phone into a scoped, multi-principal agent platform. It exposes device capabilities and MCP connections to a runtime powered by OpenAI (default `gpt-6.2-sol`) or Claude (default `claude-opus-5-5`), chosen in Settings, while enforcing authorization below the model.

The primary development device is a Samsung Galaxy Z Flip3 on Android 15. The prototype includes a posture-aware Assistant experience: the Side-key Assistant gesture works with a full UI when open and a touch-enabled cover UI when closed.

## Status

The conversational harness and Stage 12 background-runtime acceptance coverage are implemented. Runtime/recovery instrumentation passes on the API 35 SM-F711U1. The locked-runtime class currently reports four passes and one intentional skip because its secure-keyguard case requires operator unlock; live carrier, Telegram, real Notification Access delivery, force-stop, external MCP/Tailscale, posture, and voice flows still need operator evidence.

## Features

- Side-button Assistant invocation with posture-aware open-screen and cover-screen experiences.
- Samsung Side-button Photo chat shortcut: capture one picture, send it as multimodal input to the owner agent, and receive suggested next actions.
- Persistent named chats with message history, photo thumbnails, silent typed replies, and a pinned **Side button chat** shared by side-button photos and voice questions. Start it over without deleting the old thread.
- Double press and long press interrupt conversational speech and superseded local work. Follow-up questions receive the saved photo itself, not just its previous description. Physical folded-phone acceptance of this new flow is still pending.
- SMS receive, send, reply, delivery evidence, owner commands, and communications administration.
- Dialer, incoming-call UI, CallKit-style in-call integration, and voice interaction services.
- Notification listener and call-state events are recorded for audit only; they never run the model or send a reply.
- Voice capture with Android SpeechRecognizer and spoken responses with TextToSpeech.
- Device tools for battery/status, installed apps, camera, microphone, audio, radios, current location, live sensor readings, NFC, USB, contacts, private files, and screen capture.
- Scoped authorization by owner, known principal, and unknown principal, with scope-denied responses and escalation support.
- Owner provisioning, principal management, capability permission flows, Device Owner support, reboot recovery, audit records with 30-day retention, and bounded diagnostics.
- Visible `specialUse` foreground runtime service for user-authorized Telegram polling and queued work, with persistent Stop/Restart notification actions and boot/process recovery only while runtime notifications are enabled.
- Owner sessions can use camera, microphone, and screen tools from remote channels when the corresponding Android permissions are granted; non-owner background sessions remain restricted.
- Conversational harness over the OpenAI Responses API or the Claude Messages API, falling back to the other provider when the chosen one fails and both keys are saved, with explicit contracts for all 52 registered phone tools, native structured tool history, bounded recovery for failed reads, eight action rounds plus a tool-disabled final response, and resumable Room-backed checkpoints.
- HTTPS browser search and navigation with query URLs, validated redirects, and bounded response sizes and timeouts.
- Embedded Chaquopy Python 3.11 runtime for owner-authored one-shot and persistent scripts, with `dark_lord.call_tool(...)` bindings to the same scoped phone tools and artifact APIs used by the agent.
- Unified owner-scoped background jobs for work that outlives a chat turn: `jobs.start`, `jobs.status`, `jobs.list`, `jobs.stop`, and `jobs.cancel`. Audio jobs can be started and stopped independently and produce M4A files up to one hour long; video jobs produce upright MP4 files with sound, up to 10 minutes. `sendWhenDone` delivers the finished recording to the owner's Telegram. Python jobs run under the same lifecycle.
- Background job records survive process recreation as interrupted records, exclusive audio/video resources are guarded against overlap, and artifact results are returned as opaque IDs suitable for Telegram/local API delivery.
- Owner-only OpenAI and Claude API keys stored in Android Keystore; credentials are excluded from diagnostics, messages, and audit output.
- Live no-auth HTTPS Streamable HTTP MCP: saved servers are initialized, their tools discovered, and authorized tools supplied to the shared conversational harness with typed arguments and real remote execution. One unavailable server does not disable phone tools.
- App-backed `mcp_inventory` reports configured servers and distinguishes discovered tools from loaded tools. `tool_search` searches the full authorized catalog and loads matching definitions within the model's function limit.
- The local chat API records execution and sanitized output/artifact evidence. Its device suite distinguishes verified results, expected unavailable capabilities, explanations requiring review, and failures; a fluent reply alone cannot pass an execution test.
- Owner-facing MCP settings with connection status, discovered tool names/counts, last-check time, Check, and Remove. Servers that need a sign-in are not supported in this release. Inbound MCP remains a protocol foundation, not a running listener.
- Owner messages on Telegram and SMS each run in one persistent chat per channel, with history, through the same turn path as in-app chats; each local-API request gets its own short-lived chat. Messages from anyone else are recorded, not answered.
- Release signing, APK checksums, sideloading instructions, automated JVM/app tests, lint, and connected-device acceptance tests.

## Documentation

- **[Getting started](docs/getting-started.md)** — build, install, provision, configure the model, and run the first SMS/voice test.
- [Chats and the side button chat](docs/getting-started.md#chats-and-the-side-button-chat) — named conversations, photo follow-ups, interruption, and retention.
- [Connect an MCP server](docs/getting-started.md#add-an-mcp-server) — no-auth setup, discovery, access rules, and troubleshooting.
- [Verify MCP through the phone API](docs/getting-started.md#verify-mcp-through-the-phone-api) — check inventory and an actual read-only remote tool call.
- **[66-request local chat API device suite](docs/device-test/chat-api-50.md)** — exercise hardware, Python, artifacts, browser, MCP, and background jobs through the development API.
- [Harness effectiveness specification](docs/superpowers/specs/2026-09-13-harness-effectiveness-design.md) — tool contracts, deferred discovery, recovery, and evidence requirements.
- **[Dark Lord device-testing skill](.agents/skills/dark-lord-device-testing/SKILL.md)** — reusable instructions for running and interpreting the 66-request phone API suite.

- [Technical specification](SPEC.md)
- [Approved architecture and design](docs/superpowers/specs/2026-08-29-android-agent-design.md)
- [Implementation plan](docs/superpowers/plans/2026-08-29-android-agent-prototype.md)
- [Galaxy Z Flip3 reset and Device Owner provisioning](docs/device-provisioning/galaxy-z-flip3-reset-and-device-owner.md)
- [Stage 6 communications device acceptance checklist](docs/device-test/stage-6-communications.md)
- [Stage 7 capability device acceptance checklist](docs/device-test/stage-7-capabilities.md)
- [Stage 8 MCP and skills operations checklist](docs/device-test/stage-8-mcp-skills.md)
- [Stage 9 recovery and diagnostics device checklist](docs/device-test/stage-9-recovery-diagnostics.md)
- [Stage 12 folded and locked background runtime checklist](docs/device-test/stage-12-background-runtime.md)
- [Flip3 prototype acceptance checklist](docs/acceptance/flip3-prototype-checklist.md)
- [Prototype sideloading guide](docs/release/sideloading.md)

## Intended stack

Native Kotlin, Jetpack Compose, Room, Android Keystore, OpenAI Responses API, Claude Messages API, and outbound HTTPS Streamable HTTP MCP. OAuth and a live private inbound MCP listener remain future work.
