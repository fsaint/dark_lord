package com.fsaint.androidagent.runtime

import com.fsaint.androidagent.mcp.MCP_ARGUMENTS_KEY
import com.fsaint.androidagent.model.ToolCall
import com.fsaint.androidagent.model.ToolResult
import kotlinx.serialization.json.*
import java.lang.reflect.Modifier

/** Shared wire representation for model context and durable checkpoints. */
fun toolResultJson(result: ToolResult<*>): JsonObject = buildJsonObject {
    put("success", result.success)
    put("payload", toolPayloadJson(result.payload))
    put("error", result.error?.name)
    put("recoverable", result.recoverable)
    put("verification", result.verification.name)
}

fun toolPayloadJson(value: Any?, depth: Int = 0): JsonElement {
    if (depth > 12) return JsonPrimitive("[Nesting limit reached]")
    return when (value) {
        null -> JsonNull
        is JsonElement -> value
        is Boolean -> JsonPrimitive(value)
        is Number -> JsonPrimitive(value)
        is String -> JsonPrimitive(value)
        is Enum<*> -> JsonPrimitive(value.name)
        is ByteArray -> buildJsonObject { put("byteCount", value.size); put("notice", "Binary data; use Python/artifact tools to process bytes.") }
        is Map<*, *> -> buildJsonObject { value.forEach { (key, item) -> put(key.toString(), toolPayloadJson(item, depth + 1)) } }
        is Iterable<*> -> buildJsonArray { value.forEach { add(toolPayloadJson(it, depth + 1)) } }
        is Array<*> -> buildJsonArray { value.forEach { add(toolPayloadJson(it, depth + 1)) } }
        else -> {
            // Capability payloads are Kotlin data objects, not @Serializable classes. Read their
            // instance fields without invoking getters or arbitrary platform object traversal.
            if (value.javaClass.name.startsWith("com.fsaint.androidagent.")) {
                val fields = value.javaClass.declaredFields.filter { !it.isSynthetic && !Modifier.isStatic(it.modifiers) }
                buildJsonObject { fields.forEach { field ->
                    field.isAccessible = true
                    put(field.name, toolPayloadJson(field.get(value), depth + 1))
                } }
            } else JsonPrimitive(value.toString())
        }
    }
}

internal fun nativeToolHistory(turns: List<ConversationTurn>): List<JsonObject> {
    val records = mutableListOf<JsonObject>()
    val pending = mutableListOf<Pair<ToolCall, String>>()
    turns.forEachIndexed { index, turn -> when (turn) {
        is ConversationTurn.AssistantTool -> {
            val id = turn.callId ?: "call_legacy_$index"
            pending += turn.call to id
            records += buildJsonObject {
                put("type", "function_call"); put("call_id", id)
                put("name", turn.call.name.replace(Regex("[^A-Za-z0-9_-]"), "_").take(64))
                put("arguments", turn.argumentsJson ?: turn.call.arguments[MCP_ARGUMENTS_KEY] ?:
                    buildJsonObject { turn.call.arguments.forEach { (key, value) -> put(key, value) } }.toString())
            }
        }
        is ConversationTurn.ToolOutput -> {
            val paired = pending.indexOfFirst { it.first == turn.call && (turn.callId == null || it.second == turn.callId) }
            if (paired >= 0) {
                val id = pending.removeAt(paired).second
                records += buildJsonObject {
                    put("type", "function_call_output"); put("call_id", id)
                    put("output", toolResultJson(turn.result).toString())
                }
            }
        }
        is ConversationTurn.AssistantFinal -> records += buildJsonObject { put("role", "assistant"); put("content", turn.text) }
    } }
    // Interrupted legacy checkpoints can contain a call without an outcome. Do not submit
    // an invalid dangling call to Responses or infer that it is safe to execute again.
    pending.forEach { (_, id) -> records += buildJsonObject {
        put("type", "function_call_output"); put("call_id", id)
        put("output", "{\"success\":false,\"recoverable\":false,\"error\":\"FAILED\",\"payload\":\"Interrupted; execution outcome unknown.\"}")
    } }
    return records
}
