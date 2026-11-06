package com.fsaint.androidagent.runtime

import com.fsaint.androidagent.model.ToolCall
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class ToolIdempotencyKeyTest {
    @Test fun keyIsStableAcrossArgumentOrderAndVersioned() {
        val a = ToolIdempotencyKey.forCall("event-1", 2, ToolCall("sms.reply", mapOf("number" to "+1", "message" to "hi")))
        val b = ToolIdempotencyKey.forCall("event-1", 2, ToolCall("sms.reply", mapOf("message" to "hi", "number" to "+1")))
        assertEquals(a, b)
        assertTrue(a.startsWith("tool-v1:"))
        assertNotEquals(a, ToolIdempotencyKey.forCall("event-1", 3, ToolCall("sms.reply", mapOf("number" to "+1", "message" to "hi"))))
    }
}
