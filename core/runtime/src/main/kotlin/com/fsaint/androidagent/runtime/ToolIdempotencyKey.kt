package com.fsaint.androidagent.runtime

import com.fsaint.androidagent.model.ToolCall
import java.security.MessageDigest

/** Stable, non-secret idempotency key for a run/turn/tool/arguments tuple. */
object ToolIdempotencyKey {
    fun forCall(runId: String, turn: Int, call: ToolCall): String {
        require(runId.isNotBlank()) { "runId must not be blank" }
        require(turn >= 0) { "turn must not be negative" }
        val arguments = call.arguments.toSortedMap().entries.joinToString("&") { (key, value) ->
            "${lengthPrefix(key)}${lengthPrefix(value)}"
        }
        val canonical = buildString {
            append(lengthPrefix(runId))
            append(lengthPrefix(turn.toString()))
            append(lengthPrefix(call.name))
            append(lengthPrefix(call.arguments.size.toString()))
            append(arguments)
        }
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(canonical.toByteArray(Charsets.UTF_8))
            .joinToString("") { byte -> "%02x".format(byte) }
        return "tool-v1:$digest"
    }

    private fun lengthPrefix(value: String): String =
        "${value.toByteArray(Charsets.UTF_8).size}:$value"
}
