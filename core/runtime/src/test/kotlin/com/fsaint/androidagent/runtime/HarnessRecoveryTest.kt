package com.fsaint.androidagent.runtime

import com.fsaint.androidagent.model.*
import com.fsaint.androidagent.policy.*
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import org.junit.jupiter.api.Test
import kotlin.test.*

class HarnessRecoveryTest {
    private val session = ScopeRegistry().sessionFor(Principal("owner", null, PrincipalRole.OWNER), "LOCAL_API")
    private val event = AgentEvent("recovery", "chat", "local", 0, emptyMap())
    private fun request() = ConversationRequest(session, event, AgentContext(setOf("device.battery"), emptyMap()), "Check my battery")

    @Test fun failedSideEffectIsNotRetriedButModelCanExplain() = runTest {
        var executions = 0
        var calls = 0
        val model = object : ConversationModel {
            override suspend fun respond(request: ConversationRequest): ConversationResponse =
                if (calls++ < 2) ConversationResponse.Tool(ToolCall("sms.reply", mapOf("number" to "test", "message" to "test")))
                else ConversationResponse.Final("Sending was interrupted. Its outcome is unknown.")
        }
        val result = ConversationHarness(model, ScopedToolRouter(mapOf("sms.reply" to {
            executions++; ToolResult(false, error = ToolError.NETWORK_ERROR, recoverable = true)
        }))).run(request())
        assertEquals(1, executions)
        assertEquals(3, result.turns)
    }

    @Test fun budgetGivesFinalAnswerOpportunityWithoutExecutingAnotherAction() = runTest {
        var modelCalls = 0
        var executions = 0
        val model = object : ConversationModel {
            override suspend fun respond(request: ConversationRequest): ConversationResponse {
                modelCalls++
                return if (request.allowTools) ConversationResponse.Tool(ToolCall("device.battery"))
                else ConversationResponse.Final("I checked the battery eight times; the request remains incomplete.")
            }
        }
        val result = ConversationHarness(model, ScopedToolRouter(mapOf("device.battery" to {
            executions++; ToolResult(true, "72%")
        }))).run(request())
        assertEquals(8, executions)
        assertEquals(9, modelCalls)
        assertEquals(modelCalls, result.turns)
        assertEquals(ConversationStopReason.TURN_LIMIT, result.stopReason)
    }

    @Test fun catalogRefreshFailureDoesNotDisablePhoneTools() = runTest {
        val model = object : ConversationModel {
            override suspend fun respond(request: ConversationRequest): ConversationResponse =
                if (request.transcript.turns.isEmpty()) ConversationResponse.Tool(ToolCall("device.battery"))
                else ConversationResponse.Final("72%")
        }
        val extension = object : ConversationToolExtension {
            override suspend fun prepare(session: ScopedAgentSession) = ConversationToolSnapshot(refreshDefinitions = { error("discovery unavailable") })
        }
        val result = ConversationHarness(model, ScopedToolRouter(mapOf("device.battery" to { ToolResult(true, "72%") })), extension = extension).run(request())
        assertEquals("72%", result.response)
    }

    @Test fun completedSearchEffectRestoresLoadedToolsAfterRestart() = runTest {
        val effects = InMemoryEventStore()
        val search = ToolCall(MCP_SEARCH_TOOL, mapOf("query" to "mail"))
        effects.reserveToolEffect(event.id, search, 0)
        effects.completeToolEffect(event.id, search, 0, ToolResult(true, "loaded"))
        var loaded = false
        var modelCalls = 0
        val extension = object : ConversationToolExtension {
            override suspend fun prepare(session: ScopedAgentSession) = ConversationToolSnapshot(
                refreshDefinitions = {
                    mapOf(MCP_SEARCH_TOOL to RemoteToolDefinition(MCP_SEARCH_TOOL, "search", "{}")) +
                        if (loaded) mapOf("mcp_mail" to RemoteToolDefinition("mcp_mail", "mail", "{}")) else emptyMap()
                }, execute = { loaded = true; ToolResult(true, "loaded") })
        }
        val model = object : ConversationModel {
            override suspend fun respond(request: ConversationRequest): ConversationResponse =
                if (modelCalls++ == 0) ConversationResponse.Tool(search) else {
                    assertTrue("mcp_mail" in request.context.remoteTools)
                    ConversationResponse.Final("Ready")
                }
        }
        ConversationHarness(model, ScopedToolRouter(emptyMap()), toolEffects = effects, extension = extension).run(request())
    }

    @Test fun retriesRecoverableReadThenUsesItsActualResult() = runTest {
        var executions = 0
        var turns = 0
        val model = object : ConversationModel {
            override suspend fun respond(request: ConversationRequest): ConversationResponse =
                if (turns++ < 2) ConversationResponse.Tool(ToolCall("device.battery")) else {
                    assertTrue(request.transcript.turns.filterIsInstance<ConversationTurn.ToolOutput>().last().result.success)
                    ConversationResponse.Final("Battery recovered: 72%")
                }
        }
        val router = ScopedToolRouter(mapOf("device.battery" to {
            if (executions++ == 0) ToolResult(false, error = ToolError.NETWORK_ERROR, recoverable = true)
            else ToolResult(true, mapOf("percent" to 72))
        }))
        val result = ConversationHarness(model, router).run(request())
        assertEquals(2, executions)
        assertEquals("Battery recovered: 72%", result.response)
    }

    @Test fun exhaustedRetriesReturnToModelSoItCanChooseAnAlternative() = runTest {
        var executions = 0
        var turns = 0
        val model = object : ConversationModel {
            override suspend fun respond(request: ConversationRequest): ConversationResponse =
                if (turns++ < 3) ConversationResponse.Tool(ToolCall("device.battery")) else {
                    val failure = request.transcript.turns.filterIsInstance<ConversationTurn.ToolOutput>().last().result
                    assertFalse(failure.recoverable)
                    ConversationResponse.Final("The battery service is unavailable; try device settings.")
                }
        }
        val result = ConversationHarness(model, ScopedToolRouter(mapOf("device.battery" to {
            executions++; ToolResult(false, error = ToolError.NETWORK_ERROR, recoverable = true)
        }))).run(request())
        assertEquals(2, executions)
        assertEquals("The battery service is unavailable; try device settings.", result.response)
    }

    @Test fun nativeFunctionHistoryPreservesIdsTypedPayloadAndFailureMetadata() = runTest {
        var requests = 0
        val client = OpenAiHttpClient(object : OpenAiHttpTransport {
            override suspend fun execute(request: OpenAiHttpRequest): OpenAiHttpResponse {
                if (requests++ == 0) return OpenAiHttpResponse(200,
                    """{"output":[{"type":"function_call","call_id":"call_wire_17","name":"device_battery","arguments":"{}"}]}""")
                val input = Json.parseToJsonElement(request.body).jsonObject.getValue("input").jsonArray.map { it.jsonObject }
                val call = input.single { it["type"] == JsonPrimitive("function_call") }
                val output = input.single { it["type"] == JsonPrimitive("function_call_output") }
                assertEquals(JsonPrimitive("call_wire_17"), call["call_id"])
                assertEquals(call["call_id"], output["call_id"])
                val result = Json.parseToJsonElement(output.getValue("output").jsonPrimitive.content).jsonObject
                assertEquals(JsonPrimitive(72), result.getValue("payload").jsonObject["percent"])
                assertEquals(JsonPrimitive(true), result["recoverable"])
                assertEquals(JsonPrimitive("VERIFIED"), result["verification"])
                return OpenAiHttpResponse(200, """{"output_text":"72%"}""")
            }
        }, object : OpenAiApiKeyProvider { override suspend fun apiKey() = "sk-test" })
        val result = ConversationHarness(client, ScopedToolRouter(mapOf("device.battery" to {
            ToolResult(true, mapOf("percent" to 72), recoverable = true, verification = VerificationState.VERIFIED)
        }))).run(request())
        assertEquals("72%", result.response)
    }
}
