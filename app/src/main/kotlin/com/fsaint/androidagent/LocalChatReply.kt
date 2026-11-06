package com.fsaint.androidagent

import com.fsaint.androidagent.runtime.*
import com.fsaint.androidagent.artifacts.ArtifactMetadata
import com.fsaint.androidagent.artifacts.ArtifactStore
import com.fsaint.androidagent.model.VerificationState
import com.fsaint.androidagent.mcp.canonicalMcpJson
import java.net.URI
import java.security.MessageDigest
import kotlinx.serialization.json.*

/** Diagnostics come from executed tool outputs, never from the model's final prose. */
data class LocalChatReply(val reply: String, val stopReason: String, val toolCalls: JsonArray, val mcpInventory: JsonObject? = null) {
    fun toJson(): String = buildJsonObject {
        put("reply", reply); put("stopReason", stopReason); put("toolCalls", toolCalls)
        mcpInventory?.let { put("mcpInventory", it) }
    }.toString()

    companion object {
        fun from(result: ConversationResult): LocalChatReply {
            val outputs = result.transcript.turns.filterIsInstance<ConversationTurn.ToolOutput>()
            return LocalChatReply(result.response ?: "The agent did not produce a final response", result.stopReason.name,
                buildJsonArray { outputs.forEach { output -> add(buildJsonObject {
                    put("tool", output.call.name); put("success", output.result.success)
                    put("error", output.result.error?.name); put("verification", output.result.verification.name)
                    // Do not expose arguments, remote result bodies, credentials or account data.
                    semanticEvidence(output)?.let { put("evidence", it) }
                }) } },
                outputs.lastOrNull { it.call.name == MCP_INVENTORY_TOOL && it.result.success }?.result?.payload?.let {
                    runCatching { Json.parseToJsonElement(it.toString()).jsonObject }.getOrNull()
                })
        }
    }
}

/** Evidence is a narrow projection of verified outputs from first-party handlers, never reply text. */
private fun semanticEvidence(output: ConversationTurn.ToolOutput): JsonObject? {
    if (!output.result.success || output.result.verification != VerificationState.VERIFIED) return null
    val payload = output.result.payload
    val evidence = buildJsonObject {
        when {
            payload is ArtifactMetadata -> put("artifacts", JsonArray(listOf(payload.evidenceSummary())))
            payload is BrowserTools.Page -> put("page", buildJsonObject {
                runCatching { URI(payload.url).host }.getOrNull()?.let { put("host", it) }
                put("textLength", payload.text.length); put("linkCount", payload.links.size); put("truncated", payload.truncated)
            })
            output.call.name in setOf("python.exec", "python.run") && payload is String -> {
                val result = runCatching { Json.parseToJsonElement(payload).jsonObject }.getOrNull()
                (result?.get("stdout") as? JsonPrimitive)?.takeIf { it.isString }?.content?.let { stdout ->
                    put("stdoutSha256", digest(stdout.trim()))
                    runCatching { Json.parseToJsonElement(stdout.trim()) }.getOrNull()?.let {
                        put("stdoutJsonSha256", digest(canonicalMcpJson(it)))
                    }
                    put("stdoutLength", stdout.length)
                }
                // This field is appended by PythonArtifactCapture after the interpreter returns.
                // Printed JSON or artifact-looking ids inside stdout are never interpreted as evidence.
                (result?.get("artifacts") as? JsonArray)?.mapNotNull(::safeArtifactSummary)?.takeIf { it.isNotEmpty() }?.let {
                    put("artifacts", JsonArray(it))
                }
            }
            output.call.name == "jobs.list" && payload is List<*> -> {
                put("jobs", buildJsonArray { payload.take(100).forEach { item ->
                    (item as? Map<*, *>)?.let(::jobEvidence)?.let(::add)
                } })
                put("jobsTruncated", payload.size > 100)
            }
            output.call.name in setOf("jobs.start", "jobs.status", "jobs.stop", "jobs.cancel") && payload is Map<*, *> -> {
                (payload["status"] as? String)?.takeIf { it in BackgroundJobStatus.entries.map { status -> status.name } }?.let { put("jobStatus", it) }
                payload["artifact"]?.let { safeArtifactSummary(toolPayloadJson(it)) }?.let {
                    put("artifacts", JsonArray(listOf(it)))
                }
                // Placeholder sensor/radio jobs do not supply observations; never infer a count.
            }
        }
    }
    return evidence.takeIf { it.isNotEmpty() }
}

private fun digest(value: String) = MessageDigest.getInstance("SHA-256")
    .digest(value.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it.toInt() and 0xff) }

private fun jobEvidence(value: Map<*, *>): JsonObject? {
    val id = value["jobId"] as? String ?: return null
    val type = value["type"] as? String ?: return null
    val status = value["status"] as? String ?: return null
    if (!id.startsWith("job_") || status !in BackgroundJobStatus.entries.map { it.name }) return null
    return buildJsonObject {
        put("id", id); put("type", type); put("status", status)
        value["artifact"]?.let { safeArtifactSummary(toolPayloadJson(it)) }?.let { put("artifact", it) }
    }
}

private fun safeArtifactSummary(value: JsonElement): JsonObject? {
    val info = value as? JsonObject ?: return null
    val id = (info["id"] as? JsonPrimitive)?.contentOrNull ?: return null
    val mime = (info["mimeType"] as? JsonPrimitive)?.contentOrNull ?: return null
    val size = (info["sizeBytes"] as? JsonPrimitive)?.longOrNull ?: return null
    if (!id.matches(Regex("artifact_[0-9a-fA-F-]{36}")) || mime !in ArtifactStore.ALLOWED_MIME_TYPES || size <= 0) return null
    return buildJsonObject { put("id", id); put("mimeType", mime); put("sizeBytes", size) }
}
