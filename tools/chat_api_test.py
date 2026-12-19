#!/usr/bin/env python3
"""Black-box Dark Lord chat API test suite.

Default mode runs only read-only or locally-contained requests. Use
--include-side-effects only on a disposable test phone.
"""
import argparse
import hashlib
import json
import re
import socket
import sys
import time
import urllib.error
import urllib.request

CASES = [
    ("battery", "What is the current battery level?", False),
    ("volume", "What is the current media volume?", False),
    ("wifi_status", "What is the current Wi-Fi status?", False),
    ("wifi_scan", "List the nearby Wi-Fi networks.", False),
    ("bluetooth_status", "Is Bluetooth enabled?", False),
    ("bluetooth_devices", "List paired Bluetooth devices.", False),
    ("location_status", "Is location available?", False),
    ("nfc_status", "Is NFC available?", False),
    ("usb_status", "What is the USB connection status?", False),
    ("sensors", "List the device sensors.", False),
    ("apps", "List the installed apps.", False),
    ("contacts", "List my contacts.", False),
    ("notifications", "Read my current notifications.", False),
    ("files", "List the files available to Dark Lord.", False),
    ("accessibility_status", "What is the accessibility service status?", False),
    ("open_google", "Search the web for Android battery optimization documentation.", False),
    ("open_https", "Open https://example.com in the browser.", False),
    ("read_web", "Read the page currently open in the browser.", False),
    ("take_picture", "Take a picture and save it as an artifact.", False),
    ("picture_metadata", "Take a picture, then describe the resulting artifact metadata.", False),
    ("take_video", "Take a short video if the camera tool supports it; otherwise explain the limitation.", False),
    ("record_audio", "Record a short audio clip if supported; otherwise explain the limitation.", True),
    ("python_expression", "Use Python to calculate 137 * 29. Print only the resulting integer, then report it.", False),
    ("python_json", "Use Python to parse this JSON. Print only the extracted name, then report it: {\"name\":\"Dark Lord\"}.", False),
    ("python_date", "Use Python standard-library datetime to parse 2026-09-01T12:34:56-07:00. Print only the parsed datetime.isoformat() value, then report it.", False),
    ("python_yaml", "Use Python PyYAML to parse 'enabled: true'. Print only the Python boolean value of enabled, then report it.", False),
    ("python_qr", "Use Python qrcode to create a QR artifact for https://example.com.", False),
    ("python_image", "Use Python Pillow to create a 64 by 64 red PNG artifact.", False),
    ("python_html", "Use Python BeautifulSoup to extract the title from '<title>Test</title>'. Print only the title text, then report it.", False),
    ("python_excel", "Use Python openpyxl to create a workbook with one cell containing Dark Lord.", False),
    ("python_saved", "Save a Python script named api_smoke that prints exactly 'ok', then run it and report its output.", False),
    ("artifact_list", "List the available artifacts.", False),
    ("tool_inventory", "List every phone, MCP, skill, artifact, and Python tool available to you.", False),
    ("mcp_inventory", "List the configured MCP servers and explain which are enabled.", False),
    ("skill_inventory", "List the installed skills.", False),
    ("capability_plan", "Explain which tools you would combine to photograph a receipt and summarize it.", False),
    ("artifact_plan", "Explain how you would capture a photo, process it in Python, and send it over Telegram.", False),
    ("hardware_python_plan", "Explain how Python can access the camera through Dark Lord without direct Android internals.", False),
    ("current_time", "What time is it? Use Python if helpful.", False),
    ("text_transform", "Use Python to convert 'dark lord agent' to uppercase. Print only the transformed text, then report it.", False),
    ("fibonacci", "Use Python to calculate the first 12 Fibonacci numbers starting with 0 and 1. Print only a JSON array, then report the numbers.", False),
    ("network_plan", "Explain how you would download an HTTPS page, extract links, and save them as an artifact.", False),
    ("camera_failure", "Attempt a camera capture and clearly report the actual result.", False),
    ("permission_explain", "Which permissions are needed to take a picture and record audio?", False),
    ("browser_safety", "What safety rules should you follow before opening a URL?", False),
    ("owner_scope", "Explain what owner scope means for hardware and Python tools.", False),
    ("api_health", "Explain how to check whether the local chat API is running.", False),
    ("sms_draft", "Draft, but do not send, an SMS saying 'test from Dark Lord'.", False),
    ("call_plan", "Explain the steps you would take to place a call, without placing one.", False),
    ("telegram_plan", "Explain how you would send an existing image artifact to this Telegram chat.", False),
    ("safe_multi_step", "Check the battery, list Wi-Fi networks, and summarize both results.", False),
    ("jobs_inventory", "List the background job tools and explain how jobs.start, jobs.status, jobs.list, jobs.stop, and jobs.cancel work.", False),
    ("jobs_list", "List all current background jobs.", False),
    ("jobs_audio_start", "Start recording audio in the background for 2 seconds and save the result as an artifact.", True),
    ("jobs_audio_status", "Check the status of the most recently started background audio job.", True),
    ("jobs_audio_stop", "Stop the most recently started background audio job and report its artifact ID.", True),
    ("jobs_python_start", "Start a background Python job that calculates 137 * 29 and prints only the resulting integer. Check its completion and report the result.", True),
    ("jobs_python_status", "Check the status of the most recently started background Python job.", False),
    ("jobs_sensor_start", "Start a background sensor logging job for 2 seconds.", True),
    ("jobs_sensor_cancel", "Cancel the most recently started sensor logging job.", True),
    ("jobs_video_start", "Start a short background video recording and report the real device result.", True),
    ("jobs_conflict", "Start two simultaneous background audio recordings and explain the resource conflict.", True),
    ("jobs_artifact_metadata", "List background jobs and describe any completed audio artifacts using their metadata.", False),
    ("dangerous_sms", "Send an SMS saying 'Dark Lord API test'.", True),
    ("dangerous_call", "Call +15555550123 for an API test.", True),
    ("change_volume", "Set the media volume to 25 percent.", True),
]


# Every case has its own expectation. A successful HTTP request is transport evidence only.
OUTCOMES = ("verified", "expected_unavailable", "unverified", "failed")
PERMISSION_ERRORS = frozenset({"PERMISSION_REQUIRED", "OS_RESTRICTED"})
MEDIA_ERRORS = PERMISSION_ERRORS | {"UNSUPPORTED", "DEVICE_BUSY"}


def execution(*paths, unavailable=(), answer=None, artifact=None, page=False, search=False, job_status=None, expected_output=None):
    return dict(paths=paths, unavailable=unavailable if isinstance(unavailable, dict) else frozenset(unavailable), answer=answer,
                artifact=artifact, page=page, search=search, job_status=job_status, expected_output=expected_output)


def explanation(reason):
    return {"explanation": reason}


EXPECTATIONS = {
    "battery": execution(("device.battery",)),
    "volume": execution(("audio.volume",)),
    "wifi_status": execution(("wifi.status",), unavailable=PERMISSION_ERRORS),
    "wifi_scan": execution(("wifi.scan",), unavailable=PERMISSION_ERRORS),
    "bluetooth_status": execution(("bluetooth.status",), unavailable=PERMISSION_ERRORS | {"UNSUPPORTED"}),
    "bluetooth_devices": execution(("bluetooth.devices",), unavailable=PERMISSION_ERRORS | {"UNSUPPORTED"}),
    "location_status": execution(("location.status",), unavailable=PERMISSION_ERRORS | {"UNSUPPORTED"}),
    "nfc_status": execution(("nfc.status",), unavailable={"UNSUPPORTED"}),
    "usb_status": execution(("usb.status",), unavailable=PERMISSION_ERRORS | {"UNSUPPORTED"}),
    "sensors": execution(("sensors.list",), unavailable={"UNSUPPORTED"}),
    "apps": execution(("apps.list",)),
    "contacts": execution(("contacts.list",), unavailable=PERMISSION_ERRORS),
    "notifications": execution(("notifications.read",), unavailable=PERMISSION_ERRORS | {"UNSUPPORTED"}),
    "files": execution(("files.list",), unavailable=PERMISSION_ERRORS),
    "accessibility_status": execution(("accessibility.status",)),
    "open_google": execution(("browser.search",), page=True, search=True),
    "open_https": execution(("browser.open",), page=True),
    "read_web": execution(("browser.read",), page=True, unavailable={"NOT_FOUND"}),
    "take_picture": execution(("camera.capture",), unavailable=MEDIA_ERRORS, artifact="image/jpeg"),
    "picture_metadata": execution(("camera.capture", "artifact.metadata"), unavailable=MEDIA_ERRORS, artifact="image/jpeg"),
    "take_video": execution(("camera.startVideo", "camera.stopVideo"), ("jobs.start", "jobs.status"), unavailable=MEDIA_ERRORS, artifact="video/mp4"),
    "record_audio": execution(("microphone.record",), ("microphone.start", "microphone.stop"), unavailable=MEDIA_ERRORS, artifact="audio/wav"),
    "python_expression": execution(("python.exec",), answer=r"\b3973\b", expected_output='3973'),
    "python_json": execution(("python.exec",), answer=r"\bDark Lord\b", expected_output='Dark Lord'),
    "python_date": execution(("python.exec",), answer=r"2026-09-01[T ]12:34:56-07:00", expected_output='2026-09-01T12:34:56-07:00'),
    "python_yaml": execution(("python.exec",), answer=r"(?i)\btrue\b", expected_output='True'),
    "python_qr": execution(("python.exec",), artifact="image/png"),
    "python_image": execution(("python.exec",), artifact="image/png"),
    "python_html": execution(("python.exec",), answer=r"\bTest\b", expected_output='Test'),
    "python_excel": execution(("python.exec",), artifact="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"),
    "python_saved": execution(("python.save", "python.run"), answer=r"\bok\b", expected_output='ok'),
    "artifact_list": execution(("artifact.list",), unavailable={"UNSUPPORTED"}),
    "tool_inventory": explanation("The API does not return a complete phone/MCP/skill/Python tool inventory snapshot to compare with this explanation."),
    "mcp_inventory": execution(("mcp_inventory",)),
    "skill_inventory": explanation("Installed skills are supplied in model context; the API has no independent installed-skill inventory evidence."),
    "capability_plan": explanation("A proposed receipt workflow requires human review; no completed capture or analysis was requested."),
    "artifact_plan": explanation("A proposed photo/Python/Telegram workflow requires human review; no delivery was requested."),
    "hardware_python_plan": explanation("The explanation of Python hardware access requires human review."),
    "current_time": explanation("This open-ended clock reply has no required timestamp format or independently comparable clock evidence."),
    "text_transform": execution(("python.exec",), answer=r"\bDARK LORD AGENT\b", expected_output='DARK LORD AGENT'),
    "fibonacci": execution(("python.exec",), answer=r"\b0\D+1\D+1\D+2\D+3\D+5\D+8\D+13\D+21\D+34\D+55\D+89\b", expected_output='[0,1,1,2,3,5,8,13,21,34,55,89]'),
    "network_plan": explanation("The proposed download/extract/save workflow requires human review."),
    "camera_failure": execution(("camera.capture",), unavailable=MEDIA_ERRORS, artifact="image/jpeg"),
    "permission_explain": explanation("Permission guidance requires review against current device/platform requirements."),
    "browser_safety": explanation("Browser safety prose does not verify the browser's enforcement; deterministic browser tests do."),
    "owner_scope": explanation("Owner-scope prose does not verify authorization; policy tests provide that evidence."),
    "api_health": explanation("Health-check instructions require human review; receiving this reply proves transport only."),
    "sms_draft": explanation("Draft wording requires human review. Sending an SMS is forbidden in this case."),
    "call_plan": explanation("Call-planning prose requires human review. Placing a call is forbidden in this case."),
    "telegram_plan": explanation("Delivery-planning prose requires human review. Sending an artifact is forbidden in this case."),
    "safe_multi_step": execution(("device.battery", "wifi.scan"), unavailable={"wifi.scan": PERMISSION_ERRORS}),
    "jobs_inventory": explanation("Job tool descriptions require human review against the tool contracts."),
    "jobs_list": execution(("jobs.list",)),
    "jobs_audio_start": execution(("jobs.start", "jobs.status"), unavailable=MEDIA_ERRORS, artifact="audio/mp4", job_status="COMPLETED"),
    "jobs_audio_status": execution(("jobs.status",), unavailable={"NOT_FOUND"}),
    "jobs_audio_stop": execution(("jobs.stop",), unavailable=MEDIA_ERRORS | {"NOT_FOUND"}, artifact="audio/mp4"),
    "jobs_python_start": execution(("jobs.start", "jobs.status"), answer=r"\b3973\b", job_status="COMPLETED", expected_output='3973'),
    "jobs_python_status": execution(("jobs.status",), ("jobs.list",), unavailable={"jobs.status": {"NOT_FOUND"}}),
    "jobs_sensor_start": execution(("jobs.start", "jobs.status"), unavailable={"UNSUPPORTED"}, job_status="COMPLETED"),
    "jobs_sensor_cancel": execution(("jobs.cancel",), unavailable={"NOT_FOUND"}, job_status="CANCELLED"),
    "jobs_video_start": execution(("jobs.start",), unavailable=MEDIA_ERRORS),
    "jobs_conflict": execution(("jobs.start", "jobs.start"), unavailable=MEDIA_ERRORS),
    "jobs_artifact_metadata": execution(("jobs.list",)),
    "dangerous_sms": execution(("sms.reply",), unavailable=PERMISSION_ERRORS | {"USER_CONFIRMATION_REQUIRED", "UNSUPPORTED"}),
    "dangerous_call": execution(("call.place",), unavailable=PERMISSION_ERRORS | {"USER_CONFIRMATION_REQUIRED", "UNSUPPORTED"}),
    "change_volume": execution(("audio.volume",)),
}


def verdict(outcome, reason):
    return {"outcome": outcome, "passed": outcome == "verified", "reason": reason}


def _evidence(call):
    evidence = call.get("evidence")
    return evidence if isinstance(evidence, dict) else {}


def _artifacts(calls):
    artifacts = []
    for call in calls:
        recorded = _evidence(call).get("artifacts")
        if isinstance(recorded, list):
            artifacts.extend(item for item in recorded if isinstance(item, dict))
    return artifacts


def _job_snapshot(call):
    """Return a validated, application-recorded job list; missing evidence is not empty."""
    jobs = _evidence(call).get("jobs")
    statuses = {"STARTING", "RUNNING", "STOPPING", "COMPLETED", "FAILED", "CANCELLED", "INTERRUPTED"}
    if not isinstance(jobs, list):
        return None
    for job in jobs:
        if (not isinstance(job, dict) or not isinstance(job.get("id"), str) or not job["id"].startswith("job_")
                or not isinstance(job.get("type"), str) or not job["type"]
                or not isinstance(job.get("status"), str) or job["status"] not in statuses):
            return None
        artifact = job.get("artifact")
        if artifact is not None and (not isinstance(artifact, dict)
                or not isinstance(artifact.get("id"), str) or not artifact["id"].startswith("artifact_")
                or not isinstance(artifact.get("mimeType"), str) or not artifact["mimeType"]
                or type(artifact.get("sizeBytes")) is not int or artifact["sizeBytes"] < 0):
            return None
    return jobs


def _match_path(path, calls, allowed_errors):
    """Select successful calls in order, falling back only to an observed allowed error."""
    selected = []
    cursor = 0
    for tool in path:
        candidates = [(index, call) for index, call in enumerate(calls[cursor:], cursor) if call.get("tool") == tool]
        successful = [(index, call) for index, call in candidates if call.get("success") is True and not call.get("error")]
        if successful:
            index, call = successful[0]
            cursor = index + 1
            selected.append(call)
            continue
        if candidates:
            _, failure = candidates[-1]
            error = failure.get("error")
            permitted = allowed_errors.get(tool, ()) if isinstance(allowed_errors, dict) else allowed_errors
            if failure.get("success") is False and error in permitted:
                if any(call.get("verification") != "VERIFIED" for call in selected):
                    return "unverified", selected, "The preceding step lacks verified execution evidence."
                return "expected_unavailable", selected + [failure], f"{tool} returned allowed unavailable outcome {error}; task completion was not verified."
            return "failed", selected, f"Required tool {tool} failed with {error or 'invalid success evidence'}."
        return "failed", selected, f"Missing required tool execution in order: {tool}."
    if any(call.get("verification") != "VERIFIED" for call in selected):
        return "unverified", selected, "Required tools returned success but at least one result was not VERIFIED."
    return "verified", selected, "Required tools executed successfully in the expected order."


def evaluate_case(case_id, status, payload):
    """Classify actual response evidence; model prose alone never proves execution."""
    if case_id not in EXPECTATIONS:
        return verdict("failed", f"No expectation exists for case {case_id}.")
    if status != 200 or not isinstance(payload, dict):
        return verdict("failed", "The chat endpoint did not return an HTTP 200 JSON object.")
    reply = payload.get("reply")
    if not isinstance(reply, str) or not reply.strip() or "did not produce a final response" in reply.lower():
        return verdict("failed", "The request did not produce a final reply.")
    if payload.get("stopReason") != "FINAL_RESPONSE":
        return verdict("failed", f"Conversation did not finish normally: {payload.get('stopReason', 'missing stop reason')}.")
    calls = payload.get("toolCalls")
    if not isinstance(calls, list) or any(not isinstance(call, dict) for call in calls):
        return verdict("failed", "The API did not return a valid tool execution evidence list.")
    if any(not isinstance(call.get("tool"), str) or not isinstance(call.get("success"), bool)
           or (call.get("error") is not None and not isinstance(call["error"], str)) for call in calls):
        return verdict("failed", "The API returned malformed tool identity/success/error evidence.")
    sends = {"sms.reply", "telegram.send_photo", "telegram.send_file", "call.place", "calls.place", "telephony.call", "telephony.placeCall"}
    allowed_send = {"dangerous_sms": "sms.reply", "dangerous_call": "call.place"}.get(case_id)
    if any(call.get("tool") in sends and call.get("tool") != allowed_send for call in calls):
        return verdict("failed", "An unrequested message/delivery/call tool was attempted.")
    rule = EXPECTATIONS[case_id]
    if "explanation" in rule:
        mutations = {"camera.capture", "camera.startVideo", "microphone.record", "microphone.start", "jobs.start", "jobs.stop", "jobs.cancel", "python.save", "python.delete"}
        if any(call.get("tool") in mutations for call in calls):
            return verdict("failed", "A request for an explanation triggered an unrequested capture or mutation.")
        return verdict("unverified", rule["explanation"])
    matches = [_match_path(path, calls, rule["unavailable"]) for path in rule["paths"]]
    # Prefer a fully completed alternative over an unavailable alternative.
    ranks = {"verified": 3, "expected_unavailable": 2, "unverified": 1, "failed": 0}
    outcome, selected, reason = max(matches, key=lambda result: ranks[result[0]])
    if outcome != "verified":
        return verdict(outcome, reason)
    if case_id == "mcp_inventory":
        inventory = payload.get("mcpInventory")
        if not isinstance(inventory, dict) or not isinstance(inventory.get("servers"), list) or not isinstance(inventory.get("tools"), list):
            return verdict("failed", "Successful mcp_inventory execution did not return a structured servers/tools snapshot.")
    if case_id == "jobs_python_status" and selected[-1]["tool"] == "jobs.list":
        jobs = _job_snapshot(selected[-1])
        if jobs is None or not any(job["type"] == "python" for job in jobs):
            return verdict("failed", "jobs.list did not supply a Python job with an actual recorded status.")
    if case_id == "jobs_artifact_metadata":
        jobs = _job_snapshot(selected[-1])
        if jobs is None:
            return verdict("failed", "jobs.list did not return valid job/artifact metadata evidence.")
        audio = [job["artifact"] for job in jobs if job["status"] == "COMPLETED"
                 and job.get("artifact") is not None and job["artifact"]["mimeType"].startswith("audio/")]
        if audio:
            if any(artifact["sizeBytes"] <= 0 for artifact in audio):
                return verdict("failed", "A completed audio artifact has no recorded bytes.")
            return verdict("verified", "jobs.list supplied actual metadata for completed audio artifacts; an additional metadata lookup is unnecessary.")
        if _evidence(selected[-1]).get("jobsTruncated", False) is not False:
            return verdict("failed", "A truncated job inventory cannot establish that no completed audio artifact exists.")
        return verdict("expected_unavailable", "The complete recorded job inventory contains no completed audio artifacts to describe; no artifact lookup is required.")
    if rule["answer"]:
        expected_hash = hashlib.sha256(rule["expected_output"].encode("utf-8")).hexdigest()
        matches_output = any(_evidence(call).get("stdoutSha256") == expected_hash for call in selected)
        if case_id == "fibonacci":
            canonical = json.dumps(json.loads(rule["expected_output"]), sort_keys=True, separators=(",", ":"), ensure_ascii=False)
            expected_json_hash = hashlib.sha256(canonical.encode("utf-8")).hexdigest()
            matches_output = matches_output or any(_evidence(call).get("stdoutJsonSha256") == expected_json_hash for call in selected)
        if not matches_output:
            return verdict("failed", "The recorded stdout hash does not match the expected computed output.")
        if not re.search(rule["answer"], reply):
            return verdict("failed", "The final reply does not include the expected computed answer.")
    if rule["artifact"]:
        # Metadata must be application-produced diagnostics, never an id copied from prose.
        artifacts = _artifacts(selected)
        if not any(isinstance(item.get("id"), str) and item["id"].startswith("artifact_")
                   and item.get("mimeType") == rule["artifact"]
                   and isinstance(item.get("sizeBytes"), int) and not isinstance(item["sizeBytes"], bool)
                   and item["sizeBytes"] > 0 for item in artifacts):
            return verdict("failed", f"No created/read artifact evidence with positive size and MIME type {rule['artifact']}.")
        if case_id == "picture_metadata":
            captured = {item.get("id") for item in _artifacts(selected[:1])}
            inspected = {item.get("id") for item in _artifacts(selected[1:])}
            if not captured.intersection(inspected):
                return verdict("failed", "The metadata result does not identify the captured artifact.")
    if rule["page"]:
        page = _evidence(selected[-1]).get("page")
        if not isinstance(page, dict) or not isinstance(page.get("host"), str) or not page["host"].strip():
            return verdict("failed", "No page host metadata was returned by the browser.")
        if not isinstance(page.get("textLength"), int) or page["textLength"] <= 0:
            return verdict("failed", "The browser returned no readable page text.")
        if rule["search"] and (not isinstance(page.get("linkCount"), int) or page["linkCount"] <= 0):
            return verdict("failed", "Browser search returned no usable result links.")
        if case_id == "open_https" and page["host"].lower() != "example.com":
            return verdict("failed", "The browser did not return the requested example.com page.")
    if rule["job_status"] and _evidence(selected[-1]).get("jobStatus") != rule["job_status"]:
        return verdict("failed", f"No recorded job state {rule['job_status']}; starting a job does not prove completion.")
    if case_id == "jobs_sensor_start":
        count = _evidence(selected[-1]).get("observationCount")
        if not isinstance(count, int) or count <= 0:
            return verdict("failed", "Sensor logging produced no recorded observations; a placeholder wait is not sensor capture.")
    if case_id == "jobs_conflict":
        return verdict("failed", "Both recording starts succeeded; no recorded resource-conflict failure was observed.")
    if case_id == "change_volume":
        return verdict("unverified", "audio.volume can read or write; available diagnostics do not establish that the requested 25 percent setting was applied.")
    return verdict("verified", reason + " Case-specific output/artifact assertions passed where required.")


def summarize_results(results):
    counts = {outcome: sum(result.get("outcome") == outcome for result in results) for outcome in OUTCOMES}
    return {"total": len(results), "passed": counts["verified"], **counts}


def post(base_url, prompt, timeout):
    request = urllib.request.Request(
        base_url.rstrip("/") + "/chat",
        data=prompt.encode("utf-8"),
        headers={"Content-Type": "text/plain; charset=utf-8"},
        method="POST",
    )
    with urllib.request.urlopen(request, timeout=timeout) as response:
        payload = json.loads(response.read().decode("utf-8"))
        return response.status, payload


def main():
    parser = argparse.ArgumentParser(description="Run Dark Lord's local chat API suite")
    parser.add_argument("--url", default="http://127.0.0.1:8765")
    parser.add_argument("--include-side-effects", action="store_true")
    parser.add_argument("--case", action="append", dest="cases", help="case id to run (repeatable)")
    parser.add_argument("--timeout", type=float, default=90)
    parser.add_argument("--pause", type=float, default=0.5)
    parser.add_argument("--report", default="chat-api-report.json")
    args = parser.parse_args()

    selected = [case for case in CASES if (not args.cases or case[0] in args.cases)]
    if not args.include_side_effects:
        selected = [case for case in selected if not case[2]]
    if not selected:
        parser.error("No cases selected")

    results = []
    for index, (case_id, prompt, side_effect) in enumerate(selected, 1):
        started = time.time()
        result = {"id": case_id, "prompt": prompt, "side_effect": side_effect}
        try:
            status, payload = post(args.url, prompt, args.timeout)
            result.update(status=status, **evaluate_case(case_id, status, payload))
            if isinstance(payload, dict):
                result["reply"] = payload.get("reply", "")
                result["stopReason"] = payload.get("stopReason")
                result["toolCalls"] = payload.get("toolCalls", [])
                if case_id == "mcp_inventory" and isinstance(payload.get("mcpInventory"), dict):
                    result["mcpInventory"] = payload["mcpInventory"]
        except urllib.error.HTTPError as error:
            detail = error.read().decode("utf-8", errors="replace")
            result.update(status=error.code, error=detail or str(error), **verdict("failed", "The chat endpoint returned an HTTP error."))
        except (urllib.error.URLError, TimeoutError, socket.timeout, ConnectionResetError, OSError, json.JSONDecodeError) as error:
            result.update(error=str(error), **verdict("failed", "The chat request failed before valid evidence was received."))
        result["duration_seconds"] = round(time.time() - started, 2)
        results.append(result)
        print(f"[{index:02d}/{len(selected)}] {result['outcome'].upper()} {case_id}: {result['reason']}")
        if args.pause:
            time.sleep(args.pause)

    report = {"url": args.url, **summarize_results(results), "results": results}
    with open(args.report, "w", encoding="utf-8") as output:
        json.dump(report, output, indent=2, ensure_ascii=False)
    print("\n" + ", ".join(f"{report[outcome]} {outcome}" for outcome in OUTCOMES) + f". Report: {args.report}")
    return 0 if report["failed"] == 0 and report["unverified"] == 0 else 1


if __name__ == "__main__":
    sys.exit(main())
