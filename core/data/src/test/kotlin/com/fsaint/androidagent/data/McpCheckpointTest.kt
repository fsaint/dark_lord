package com.fsaint.androidagent.data

import androidx.test.core.app.ApplicationProvider
import com.fsaint.androidagent.model.*
import com.fsaint.androidagent.runtime.*
import com.fsaint.androidagent.policy.*
import kotlinx.serialization.json.*
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.*

@RunWith(RobolectricTestRunner::class)
class McpCheckpointTest {
    @Test fun legacyParameterizedOutputsStayPairedAfterMigrationAndReachNativeContext() = runTest {
        val db = AgentDatabaseTestFactory.inMemory(ApplicationProvider.getApplicationContext())
        try {
            val repository = DurableStateRepository(db.durableStateDao())
            fun encoded(value: String) = android.util.Base64.encodeToString(value.toByteArray(), android.util.Base64.NO_WRAP)
            val legacy = listOf(
                "A|${encoded("browser.open")}|${encoded("url=https://first.test")}",
                "O|${encoded("browser.open")}|${encoded("First page result")}",
                "A|${encoded("browser.open")}|${encoded("url=https://second.test")}",
                "O|${encoded("browser.open")}|${encoded("Second page result containing x=y")}",
            )
            legacy.forEachIndexed { index, row -> repository.save(ConversationMessageEntity("legacy:$index", "legacy", index.toLong(), row.toByteArray())) }
            val store = RoomConversationCheckpointStore(repository)
            val restored = store.load("legacy")!!
            val outputs = restored.turns.filterIsInstance<ConversationTurn.ToolOutput>()
            assertEquals(listOf("https://first.test", "https://second.test"), outputs.map { it.call.arguments["url"] })
            assertEquals(listOf("First page result", "Second page result containing x=y"), outputs.map { it.result.payload })
            store.save("migrated", restored)
            val migrated = store.load("migrated")!!
            assertEquals(restored, migrated)
            val client = OpenAiHttpClient(object : OpenAiHttpTransport {
                override suspend fun execute(request: OpenAiHttpRequest): OpenAiHttpResponse {
                    val input = Json.parseToJsonElement(request.body).jsonObject.getValue("input").jsonArray.map { it.jsonObject }
                    val calls = input.filter { it["type"] == JsonPrimitive("function_call") }
                    val results = input.filter { it["type"] == JsonPrimitive("function_call_output") }
                    assertEquals(2, calls.size)
                    assertEquals(calls.map { it["call_id"] }, results.map { it["call_id"] })
                    assertEquals(listOf("First page result", "Second page result containing x=y"), results.map {
                        Json.parseToJsonElement(it.getValue("output").jsonPrimitive.content).jsonObject.getValue("payload").jsonPrimitive.content
                    })
                    return OpenAiHttpResponse(200, """{"output_text":"Both saved pages are available."}""")
                }
            }, object : OpenAiApiKeyProvider { override suspend fun apiKey() = "sk-test" })
            val owner = ScopeRegistry().sessionFor(Principal("owner", null, PrincipalRole.OWNER), "LOCAL_API")
            assertEquals(ConversationResponse.Final("Both saved pages are available."), client.respond(ConversationRequest(owner,
                AgentEvent("legacy", "chat", "local", 0, emptyMap()), AgentContext(setOf("browser.open"), emptyMap()), "Summarize the saved pages", transcript = migrated)))
        } finally { db.close() }
    }

    @Test fun modernMalformedSameNameOutputIsNotReassignedToAnotherCall() = runTest {
        val db = AgentDatabaseTestFactory.inMemory(ApplicationProvider.getApplicationContext())
        try {
            val store = RoomConversationCheckpointStore(DurableStateRepository(db.durableStateDao()))
            val requested = ToolCall("browser.open", mapOf("url" to "https://requested.test"))
            val different = ToolCall("browser.open", mapOf("url" to "https://different.test"))
            store.save("modern", ConversationTranscript(listOf(
                ConversationTurn.AssistantTool(requested, "native-id", """{"url":"https://requested.test"}"""),
                ConversationTurn.ToolOutput(different, ToolResult(true, "Unmatched result"), "native-id")), 1))
            val restored = store.load("modern")!!
            assertEquals(requested, (restored.turns[0] as ConversationTurn.AssistantTool).call)
            assertEquals(different, (restored.turns[1] as ConversationTurn.ToolOutput).call)
            assertEquals("native-id", (restored.turns[1] as ConversationTurn.ToolOutput).callId)
        } finally { db.close() }
    }

    @Test fun checkpointRetainsNativeIdsAndStructuredPayload() = runTest {
        val db = AgentDatabaseTestFactory.inMemory(ApplicationProvider.getApplicationContext())
        try {
            val store = RoomConversationCheckpointStore(DurableStateRepository(db.durableStateDao()))
            val call = ToolCall("device.battery")
            store.save("native", ConversationTranscript(listOf(
                ConversationTurn.AssistantTool(call, "call_42", "{}"),
                ConversationTurn.ToolOutput(call, ToolResult(true, mapOf("percent" to 72)), "call_42")), 1))
            val restored = store.load("native")!!
            assertEquals("call_42", (restored.turns[0] as ConversationTurn.AssistantTool).callId)
            val output = restored.turns[1] as ConversationTurn.ToolOutput
            assertEquals("call_42", output.callId)
            assertEquals("{\"percent\":72}", toolPayloadJson(output.result.payload).toString())
        } finally { db.close() }
    }
    @Test fun legacyCheckpointRemainsReadable() = runTest {
        val db = AgentDatabaseTestFactory.inMemory(ApplicationProvider.getApplicationContext())
        try {
            val repository = DurableStateRepository(db.durableStateDao())
            fun encoded(value: String) = android.util.Base64.encodeToString(value.toByteArray(), android.util.Base64.NO_WRAP)
            repository.save(ConversationMessageEntity("legacy:0", "legacy", 0, "A|${encoded("device.battery")}|${encoded("label=old")}".toByteArray()))
            repository.save(ConversationMessageEntity("legacy:1", "legacy", 1, "F|${encoded("Done")}".toByteArray()))
            val restored = RoomConversationCheckpointStore(repository).load("legacy")!!
            assertEquals(ToolCall("device.battery", mapOf("label" to "old")), (restored.turns[0] as ConversationTurn.AssistantTool).call)
            assertEquals("Done", (restored.turns[1] as ConversationTurn.AssistantFinal).text)
        } finally { db.close() }
    }
    @Test fun checkpointKeepsNestedJsonAndFailureOutcome() = runTest {
        val db = AgentDatabaseTestFactory.inMemory(ApplicationProvider.getApplicationContext())
        try {
            val store = RoomConversationCheckpointStore(DurableStateRepository(db.durableStateDao()))
            val call = ToolCall("mcp_server_tool", mapOf("_mcp_arguments_json" to """{"items":[null,true,3,{"q":"a&b=c"}]}"""))
            val result = ToolResult<Any>(false, payload = "failure", error = ToolError.NETWORK_ERROR, recoverable = false)
            store.save("fixture", ConversationTranscript(listOf(ConversationTurn.AssistantTool(call), ConversationTurn.ToolOutput(call, result)), 1))
            val restored = store.load("fixture")!!
            assertEquals(1, restored.nextTurn)
            assertEquals(call, (restored.turns[0] as ConversationTurn.AssistantTool).call)
            val output = restored.turns[1] as ConversationTurn.ToolOutput
            assertEquals(call, output.call)
            assertFalse(output.result.success)
            assertEquals(ToolError.NETWORK_ERROR, output.result.error)
        } finally { db.close() }
    }
}
