package com.fsaint.androidagent

import com.fsaint.androidagent.artifacts.ArtifactStore
import com.fsaint.androidagent.model.*
import com.fsaint.androidagent.runtime.*
import kotlinx.serialization.json.*
import org.junit.jupiter.api.Test
import java.nio.file.Files
import kotlin.test.*

class LocalChatEvidenceTest {
    @Test fun structuredStdoutEvidenceIgnoresJsonWhitespaceButPreservesValues() {
        fun digest(stdout: String) = entry(reply("python.exec", ToolResult(true,
            buildJsonObject { put("stdout", stdout) }.toString(), verification = VerificationState.VERIFIED)))
            .getValue("evidence").jsonObject.getValue("stdoutJsonSha256")
        assertEquals(digest("[0,1,1,2,3]"), digest("[0, 1, 1, 2, 3]\n"))
        assertNotEquals(digest("[0,1,1,2,3]"), digest("[0,1,1,2,4]"))
        assertEquals(digest("{\"a\":1,\"b\":2}"), digest("{\"b\":2,\"a\":1}"))
    }

    @Test fun jobListEvidenceShowsObservedTypesAndArtifactsWithoutConfiguration() {
        val payload = listOf(mapOf("jobId" to "job_test", "type" to "python", "status" to "COMPLETED", "config" to "PRIVATE_CODE"))
        val output = reply("jobs.list", ToolResult(true, payload, verification = VerificationState.VERIFIED))
        val evidence = entry(output).getValue("evidence").jsonObject
        val job = evidence.getValue("jobs").jsonArray.single().jsonObject
        assertEquals(JsonPrimitive("job_test"), job["id"])
        assertEquals(JsonPrimitive("python"), job["type"])
        assertEquals(JsonPrimitive("COMPLETED"), job["status"])
        assertEquals(JsonPrimitive(false), evidence["jobsTruncated"])
        assertFalse(output.contains("PRIVATE_CODE"))
    }
    @Test fun computedOutputHasStableDigestWithoutRawOutputOrArguments() {
        val output = reply("python.exec", ToolResult(true, """{"stdout":"  3973\n","secret":"PRIVATE_PAYLOAD"}""", verification = VerificationState.VERIFIED))
        val evidence = entry(output).getValue("evidence").jsonObject
        assertEquals("979d26d3a739d909d5a2d358068f1f3fe1364dc888883e5eaae71d57c745c827", evidence.getValue("stdoutSha256").jsonPrimitive.content)
        assertEquals(7, evidence.getValue("stdoutLength").jsonPrimitive.int)
        assertFalse(output.contains("3973"))
        assertFalse(output.contains("PRIVATE_PAYLOAD"))
        assertFalse(output.contains("SECRET_ARGUMENT"))
    }

    @Test fun browserEvidenceDoesNotIncludePageTextUrlQueryOrLinks() {
        val page = BrowserTools.Page("https://example.com/private?token=PRIVATE_QUERY", "PRIVATE_PAGE", listOf("https://other.example/PRIVATE_LINK"), true)
        val output = reply("browser.open", ToolResult(true, page, verification = VerificationState.VERIFIED))
        val evidence = entry(output).getValue("evidence").jsonObject.getValue("page").jsonObject
        assertEquals(JsonPrimitive("example.com"), evidence["host"])
        assertEquals(JsonPrimitive(12), evidence["textLength"])
        assertEquals(JsonPrimitive(1), evidence["linkCount"])
        assertEquals(JsonPrimitive(true), evidence["truncated"])
        assertFalse(output.contains("PRIVATE_"))
    }

    @Test fun capturedArtifactEvidenceComesFromRealMetadataWithoutBytes() {
        val folder = Files.createTempDirectory("chat-evidence").toFile()
        try {
            val artifact = ArtifactStore(folder).store("PRIVATE_BYTES".toByteArray(), "text/plain")
            val output = reply("camera.capture", ToolResult(true, artifact, verification = VerificationState.VERIFIED))
            val evidence = entry(output).getValue("evidence").jsonObject.getValue("artifacts").jsonArray.single().jsonObject
            assertEquals(JsonPrimitive(artifact.id), evidence["id"])
            assertEquals(JsonPrimitive("text/plain"), evidence["mimeType"])
            assertEquals(JsonPrimitive(13), evidence["sizeBytes"])
            assertEquals(setOf("id", "mimeType", "sizeBytes"), evidence.keys)
            assertFalse(output.contains("PRIVATE_BYTES"))
        } finally { folder.deleteRecursively() }
    }

    @Test fun pythonArtifactWriteSurvivesJsonPayloadAndProducesSafeEvidence() {
        val folder = Files.createTempDirectory("python-chat-evidence").toFile()
        try {
            val capture = PythonArtifactCapture(ArtifactStore(folder))
            val id = capture.create("PRIVATE_BYTES".toByteArray(), "text/plain")
            val payload = capture.decorate("""{"stdout":"PRIVATE_STDOUT","artifacts":[{"id":"MODEL_FABRICATED"}]}""")
            val output = reply("python.run", ToolResult(true, payload, verification = VerificationState.VERIFIED))
            val evidence = entry(output).getValue("evidence").jsonObject
            assertEquals(JsonPrimitive(id), evidence.getValue("artifacts").jsonArray.single().jsonObject["id"])
            assertEquals(64, evidence.getValue("stdoutSha256").jsonPrimitive.content.length)
            assertFalse(output.contains("PRIVATE_"))
            assertFalse(output.contains("MODEL_FABRICATED"))
        } finally { folder.deleteRecursively() }
    }

    @Test fun failedAndUnverifiedCallsDoNotProduceVerifiedSemanticEvidence() {
        for (result in listOf(
            ToolResult(false, """{"stdout":"3973"}""", ToolError.FAILED, verification = VerificationState.VERIFIED),
            ToolResult(true, """{"stdout":"3973"}""", verification = VerificationState.UNVERIFIED),
        )) assertNull(entry(reply("python.exec", result))["evidence"])
    }

    @Test fun arbitraryRemoteJsonAndPrintedArtifactIdsCannotBecomeArtifactEvidence() {
        assertNull(entry(reply("mcp_remote", ToolResult(true, """{"stdout":"3973","artifacts":[{"id":"fake"}]}""", verification = VerificationState.VERIFIED)))["evidence"])
        val evidence = entry(reply("python.exec", ToolResult(true, """{"stdout":"artifact_fabricated"}""", verification = VerificationState.VERIFIED))).getValue("evidence").jsonObject
        assertTrue(evidence["artifacts"] == null || evidence["artifacts"] == JsonArray(emptyList()))
    }

    @Test fun jobEvidenceContainsStateWithoutSavedCodeOrProgressText() {
        val payload = mapOf("status" to "COMPLETED", "config" to mapOf("code" to "PRIVATE_CODE"), "progress" to "PRIVATE_PROGRESS")
        val output = reply("jobs.status", ToolResult(true, payload, verification = VerificationState.VERIFIED))
        assertEquals(JsonPrimitive("COMPLETED"), entry(output).getValue("evidence").jsonObject["jobStatus"])
        assertFalse(output.contains("PRIVATE_"))
        assertNull(entry(output).getValue("evidence").jsonObject["observationCount"])
    }

    private fun reply(name: String, result: ToolResult<*>): String {
        val call = ToolCall(name, mapOf("code" to "SECRET_ARGUMENT"))
        val normalized = ToolResult<Any>(result.success, result.payload, result.error, result.recoverable, result.verification)
        return LocalChatReply.from(ConversationResult("Done", ConversationTranscript(listOf(ConversationTurn.ToolOutput(call, normalized))), 1, listOf(call), ConversationStopReason.FINAL_RESPONSE)).toJson()
    }
    private fun entry(value: String) = Json.parseToJsonElement(value).jsonObject.getValue("toolCalls").jsonArray.single().jsonObject
}
