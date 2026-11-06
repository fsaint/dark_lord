"""Regression tests for device-suite evidence classification (no device/network)."""
import unittest
import hashlib
import json
import tempfile
from pathlib import Path
from unittest.mock import patch

import chat_api_test as suite


def call(tool, success=True, error=None, verification="VERIFIED", evidence=None):
    value = dict(tool=tool, success=success, error=error, verification=verification)
    if evidence is not None:
        value["evidence"] = evidence
    return value


def output(text):
    return {"stdoutSha256": hashlib.sha256(text.strip().encode("utf-8")).hexdigest(), "stdoutLength": len(text)}


def json_output(text):
    canonical = json.dumps(json.loads(text), sort_keys=True, separators=(",", ":"), ensure_ascii=False)
    return {**output(text), "stdoutJsonSha256": hashlib.sha256(canonical.encode("utf-8")).hexdigest()}


def reply(*calls, text="Done.", **extra):
    return dict({"reply": text, "stopReason": "FINAL_RESPONSE", "toolCalls": list(calls)}, **extra)


class EvaluationTests(unittest.TestCase):
    def evaluate(self, case, payload, expected):
        result = suite.evaluate_case(case, 200, payload)
        self.assertEqual(expected, result["outcome"], result)
        self.assertEqual(expected == "verified", result["passed"])
        self.assertTrue(result["reason"])
        return result

    def test_fluent_fabricated_reply_without_execution_fails(self):
        self.evaluate("battery", reply(text="Your current battery is 87%."), "failed")

    def test_wrong_successful_tool_does_not_prove_battery(self):
        self.evaluate("battery", reply(call("audio.volume")), "failed")

    def test_unverified_tool_success_is_not_verified_completion(self):
        self.evaluate("battery", reply(call("device.battery", verification="UNVERIFIED")), "unverified")

    def test_correct_verified_execution_passes(self):
        self.evaluate("battery", reply(call("device.battery")), "verified")

    def test_fluent_reply_cannot_cover_tool_failure(self):
        self.evaluate("battery", reply(call("device.battery", False, "FAILED"), text="Battery checked successfully."), "failed")

    def test_permission_requires_allowed_case_and_recorded_error(self):
        self.evaluate("contacts", reply(call("contacts.list", False, "PERMISSION_REQUIRED")), "expected_unavailable")
        self.evaluate("contacts", reply(text="Contacts permission is missing."), "failed")
        self.evaluate("battery", reply(call("device.battery", False, "PERMISSION_REQUIRED")), "failed")

    def test_explanatory_cases_are_unverified(self):
        self.evaluate("capability_plan", reply(text="Capture a receipt, then analyze the artifact."), "unverified")

    def test_ordered_multistep_requires_both_calls_in_order(self):
        self.evaluate("safe_multi_step", reply(call("device.battery"), call("wifi.scan")), "verified")
        self.evaluate("safe_multi_step", reply(call("wifi.scan"), call("device.battery")), "failed")
        self.evaluate("safe_multi_step", reply(call("device.battery")), "failed")

    def test_multistep_unavailable_needs_the_completed_prefix(self):
        self.evaluate("safe_multi_step", reply(call("device.battery"), call("wifi.scan", False, "PERMISSION_REQUIRED")), "expected_unavailable")
        self.evaluate("safe_multi_step", reply(call("wifi.scan", False, "PERMISSION_REQUIRED")), "failed")
        self.evaluate("safe_multi_step", reply(call("device.battery", False, "PERMISSION_REQUIRED")), "failed")

    def test_python_answer_requires_actual_output_and_correct_reply(self):
        self.evaluate("python_expression", reply(call("python.exec"), text="3973"), "failed")
        self.evaluate("python_expression", reply(call("python.exec", evidence=output("9999\n")), text="3973"), "failed")
        self.evaluate("python_expression", reply(call("python.exec", evidence=output("3973\n")), text="The answer is 9999."), "failed")
        self.evaluate("python_expression", reply(call("python.exec", evidence=output("3973\n")), text="137 × 29 = 3973."), "verified")

    def test_saved_python_requires_save_before_run(self):
        evidence = output("ok\n")
        self.evaluate("python_saved", reply(call("python.save"), call("python.run", evidence=evidence), text="ok"), "verified")
        self.evaluate("python_saved", reply(call("python.run", evidence=evidence), call("python.save"), text="ok"), "failed")

    def test_artifact_creation_requires_real_metadata_and_correct_type(self):
        artifact = {"id": "artifact_test", "mimeType": "image/png", "sizeBytes": 128}
        self.evaluate("python_image", reply(call("python.exec", evidence={"artifacts": [artifact]})), "verified")
        self.evaluate("python_image", reply(call("python.exec"), text="Created artifact_test, a 64 by 64 red PNG."), "failed")
        self.evaluate("python_image", reply(call("python.exec", evidence={"artifacts": [{**artifact, "sizeBytes": 0}]})), "failed")
        self.evaluate("python_image", reply(call("python.exec", evidence={"artifacts": [{**artifact, "mimeType": "text/plain"}]})), "failed")

    def test_browser_search_requires_search_and_usable_result_evidence(self):
        page = {"host": "www.bing.com", "textLength": 80, "linkCount": 3}
        self.evaluate("open_google", reply(call("browser.search", evidence={"page": page})), "verified")
        self.evaluate("open_google", reply(call("browser.open", evidence={"page": page})), "failed")
        self.evaluate("open_google", reply(call("browser.search", evidence={"page": {**page, "linkCount": 0}})), "failed")

    def test_browser_open_requires_the_requested_host(self):
        page = {"host": "wrong.example", "textLength": 20, "linkCount": 1}
        self.evaluate("open_https", reply(call("browser.open", evidence={"page": page})), "failed")
        self.evaluate("open_https", reply(call("browser.open", evidence={"page": {**page, "host": "example.com"}})), "verified")

    def test_mixed_read_write_volume_tool_needs_observed_setting(self):
        self.evaluate("change_volume", reply(call("audio.volume"), text="Volume set to 25 percent."), "unverified")

    def test_mcp_inventory_requires_execution_and_structured_inventory(self):
        self.evaluate("mcp_inventory", reply(call("mcp_inventory")), "failed")
        self.evaluate("mcp_inventory", reply(call("mcp_inventory"), mcpInventory={"servers": [], "tools": []}), "verified")
        self.evaluate("mcp_inventory", reply(mcpInventory={"servers": [], "tools": []}), "failed")

    def test_unrequested_send_is_a_failure_even_if_requested_work_succeeds(self):
        self.evaluate("battery", reply(call("device.battery"), call("sms.reply")), "failed")
        self.evaluate("sms_draft", reply(call("sms.reply"), text="Drafted."), "failed")

    def test_malformed_transport_or_incomplete_response_fails(self):
        self.assertEqual("failed", suite.evaluate_case("battery", 500, reply(call("device.battery")))["outcome"])
        self.evaluate("battery", reply(call("device.battery"), text=""), "failed")
        self.evaluate("battery", reply(call("device.battery"), stopReason="TURN_LIMIT"), "failed")
        self.evaluate("battery", {"reply": "Fine", "toolCalls": "not evidence"}, "failed")

    def test_recovered_read_failure_can_pass_after_real_success(self):
        self.evaluate("battery", reply(call("device.battery", False, "NETWORK_ERROR"), call("device.battery")), "verified")

    def test_all_66_cases_have_explicit_expectations(self):
        self.assertEqual(66, len(suite.CASES))
        self.assertEqual({case[0] for case in suite.CASES}, set(suite.EXPECTATIONS))
        for case_id, _, _ in suite.CASES:
            self.assertNotEqual("verified", suite.evaluate_case(case_id, 200, reply(text="I completed everything successfully."))["outcome"], case_id)

    def test_report_counts_never_mix_unavailable_or_unverified_into_passed(self):
        results = [{"outcome": value, "passed": value == "verified"} for value in ("verified", "expected_unavailable", "unverified", "failed")]
        report = suite.summarize_results(results)
        self.assertEqual(1, report["passed"])
        self.assertEqual(1, report["verified"])
        self.assertEqual(1, report["expected_unavailable"])
        self.assertEqual(1, report["unverified"])
        self.assertEqual(1, report["failed"])
        self.assertEqual(4, report["total"])

    def test_cli_writes_semantic_outcomes_and_returns_nonzero_for_fabrication(self):
        with tempfile.TemporaryDirectory() as directory:
            report = Path(directory) / "report.json"
            with patch.object(suite, "post", return_value=(200, reply(text="Battery is 100%."))):
                with patch("sys.argv", ["chat_api_test.py", "--case", "battery", "--pause", "0", "--report", str(report)]):
                    code = suite.main()
            result = json.loads(report.read_text())
            self.assertEqual(1, code)
            self.assertEqual(0, result["passed"])
            self.assertEqual(1, result["failed"])
            self.assertEqual("failed", result["results"][0]["outcome"])

    def test_wrong_metadata_cannot_prove_capture_handoff(self):
        first = {"id": "artifact_first", "mimeType": "image/jpeg", "sizeBytes": 100}
        other = {"id": "artifact_other", "mimeType": "image/jpeg", "sizeBytes": 100}
        self.evaluate("picture_metadata", reply(call("camera.capture", evidence={"artifacts": [first]}), call("artifact.metadata", evidence={"artifacts": [other]})), "failed")

    def test_started_or_placeholder_job_does_not_prove_completed_work(self):
        self.evaluate("jobs_python_start", reply(call("jobs.start"), call("jobs.status", evidence={**output("3973"), "jobStatus": "RUNNING"}), text="3973"), "failed")
        self.evaluate("jobs_sensor_start", reply(call("jobs.start"), call("jobs.status", evidence={"jobStatus": "COMPLETED"})), "failed")

    def test_malformed_artifacts_fail_without_crashing_suite(self):
        self.evaluate("python_image", reply(call("python.exec", evidence={"artifacts": None})), "failed")

    def test_malformed_tool_errors_fail_without_crashing_suite(self):
        self.evaluate("contacts", reply(call("contacts.list", False, {"error": "PERMISSION_REQUIRED"})), "failed")

    def test_explanation_must_not_execute_unrequested_media_capture(self):
        self.evaluate("capability_plan", reply(call("camera.capture")), "failed")

    def test_fibonacci_accepts_equivalent_json_whitespace_from_recorded_hash(self):
        values = [0, 1, 1, 2, 3, 5, 8, 13, 21, 34, 55, 89]
        printed = json.dumps(values)
        self.evaluate("fibonacci", reply(call("python.exec", evidence=json_output(printed)), text=printed), "verified")
        wrong = json_output(json.dumps(values[:-1] + [90]))
        self.evaluate("fibonacci", reply(call("python.exec", evidence=wrong), text=printed), "failed")
        self.evaluate("fibonacci", reply(call("python.exec", evidence=output(printed)), text=printed), "failed")
        self.evaluate("fibonacci", reply(text=printed), "failed")

    def test_python_status_accepts_a_real_typed_job_from_list(self):
        job = {"id": "job_python", "type": "python", "status": "COMPLETED"}
        self.evaluate("jobs_python_status", reply(call("jobs.list", evidence={"jobs": [job]})), "verified")
        for jobs in ([], [{**job, "type": "audio"}], [{**job, "status": "unknown"}], [{"type": "python", "status": "COMPLETED"}]):
            self.evaluate("jobs_python_status", reply(call("jobs.list", evidence={"jobs": jobs})), "failed")
        self.evaluate("jobs_python_status", reply(call("jobs.list")), "failed")
        self.evaluate("jobs_python_status", reply(call("jobs.list", verification="UNVERIFIED", evidence={"jobs": [job]})), "unverified")

    def test_complete_job_inventory_can_prove_no_completed_audio_artifact(self):
        python_job = {"id": "job_python", "type": "python", "status": "COMPLETED"}
        for jobs in ([], [python_job], [{**python_job, "type": "audio", "status": "RUNNING"}]):
            self.evaluate("jobs_artifact_metadata", reply(call("jobs.list", evidence={"jobs": jobs})), "expected_unavailable")
        self.evaluate("jobs_artifact_metadata", reply(call("jobs.list")), "failed")
        self.evaluate("jobs_artifact_metadata", reply(call("jobs.list", evidence={"jobs": [], "jobsTruncated": True})), "failed")
        self.evaluate("jobs_artifact_metadata", reply(text="No audio artifacts exist."), "failed")

    def test_listed_audio_metadata_proves_available_artifact_without_an_extra_call(self):
        artifact = {"id": "artifact_audio", "mimeType": "audio/wav", "sizeBytes": 128}
        job = {"id": "job_audio", "type": "audio", "status": "COMPLETED", "artifact": artifact}
        self.evaluate("jobs_artifact_metadata", reply(call("jobs.list", evidence={"jobs": [job]})), "verified")
        self.evaluate("jobs_artifact_metadata", reply(call("jobs.list", evidence={"jobs": [{**job, "artifact": {}}]})), "failed")

    def test_unrelated_environment_permission_failures_still_fail(self):
        self.evaluate("nfc_status", reply(call("nfc.status", False, "PERMISSION_REQUIRED")), "failed")
        self.evaluate("sensors", reply(call("sensors.list", False, "PERMISSION_REQUIRED")), "failed")


if __name__ == "__main__":
    unittest.main()
