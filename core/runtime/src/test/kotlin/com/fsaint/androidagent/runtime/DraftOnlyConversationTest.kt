package com.fsaint.androidagent.runtime

import com.fsaint.androidagent.model.*
import com.fsaint.androidagent.policy.*
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import kotlin.test.*

class DraftOnlyConversationTest {
    private val scopes = ScopeRegistry()
    private val owner = scopes.sessionFor(Principal("owner", null, PrincipalRole.OWNER), "LOCAL_API")
    private val phoneTools = setOf("sms.reply", "python.exec", "python.run", "jobs.start", "contacts.list")
    private fun request(text: String) = ConversationRequest(owner, AgentEvent("draft", "chat", "local", 0, emptyMap()),
        AgentContext(phoneTools, emptyMap()), text)
    private fun extension(onExecute: (ToolCall) -> Unit = {}) = object : ConversationToolExtension {
        override suspend fun prepare(session: ScopedAgentSession) = ConversationToolSnapshot(
            definitions = listOf(MCP_SEARCH_TOOL, MCP_INVENTORY_TOOL, "mcp_read", "mcp_write").associateWith {
                RemoteToolDefinition(it, "Fixture $it", """{"type":"object"}""")
            },
            isReadOnly = { it in setOf(MCP_SEARCH_TOOL, MCP_INVENTORY_TOOL, "mcp_read") },
            execute = { onExecute(it); ToolResult(true, "Retrieved information") },
        )
    }

    @Test fun explicitDraftOnlyRequestsExposeOnlyReadOnlyToolsAndFinalReplyGuidance() = runTest {
        for (text in listOf("Draft, but do not send, an SMS saying test.", "Draft an SMS; don't send it.", "Draft an SMS without sending it.", "DRAFT a message, DON’T SEND it.")) {
            val model = object : ConversationModel {
                override suspend fun respond(request: ConversationRequest): ConversationResponse {
                    assertEquals(setOf("contacts.list"), request.context.resources, text)
                    assertEquals(setOf(MCP_SEARCH_TOOL, MCP_INVENTORY_TOOL, "mcp_read"), request.context.remoteTools.keys, text)
                    assertTrue(request.groundingNotice.contains("draft", ignoreCase = true))
                    assertTrue(request.groundingNotice.contains("final reply", ignoreCase = true))
                    return ConversationResponse.Final("test")
                }
            }
            assertEquals("test", ConversationHarness(model, ScopedToolRouter(emptyMap()), extension = extension()).run(request(text)).response)
        }
    }

    @Test fun disallowedModelSelectionsNeverDispatchOrReserveEffects() = runTest {
        for (name in listOf("sms.reply", "python.exec", "python.run", "jobs.start", "mcp_write")) {
            var executions = 0
            var reservations = 0
            var turns = 0
            val blockedEvidence = mutableListOf<ToolResult<Any>>()
            val model = object : ConversationModel {
                override suspend fun respond(request: ConversationRequest): ConversationResponse {
                    if (turns++ == 0) return ConversationResponse.Tool(ToolCall(name, mapOf("number" to "+15555550100", "message" to "test")), "attempt-1")
                    val output = request.transcript.turns.filterIsInstance<ConversationTurn.ToolOutput>().single()
                    assertEquals("attempt-1", output.callId)
                    assertEquals(ToolError.SCOPE_DENIED, output.result.error)
                    assertFalse(output.result.recoverable)
                    return ConversationResponse.Final("Draft: test")
                }
            }
            val effects = object : EventStore by InMemoryEventStore() {
                override suspend fun reserveToolEffect(eventId: String, tool: ToolCall, turn: Int): ToolEffectReservation {
                    reservations++
                    return ToolEffectReservation.Reserved
                }
            }
            val handlers = phoneTools.associateWith {
                val handler: suspend (ToolCall) -> ToolResult<Any> = { executions++; ToolResult(true, "Executed") }
                handler
            }
            val harness = ConversationHarness(model, ScopedToolRouter(handlers),
                toolEffects = effects, extension = extension { executions++ })
            val result = harness.run(request("Draft, but do not send, an SMS saying test.").copy(onToolResult = { _, _, output -> blockedEvidence += output }))
            assertEquals("Draft: test", result.response)
            assertEquals(0, executions, name)
            assertEquals(0, reservations, name)
            assertEquals(ToolError.SCOPE_DENIED, blockedEvidence.single().error)
        }
    }

    @Test fun readOnlyRetrievalRemainsAvailableWhileDrafting() = runTest {
        for (name in listOf("contacts.list", "mcp_read", MCP_SEARCH_TOOL)) {
            var executions = 0
            var turns = 0
            val model = object : ConversationModel {
                override suspend fun respond(request: ConversationRequest) = if (turns++ == 0) ConversationResponse.Tool(ToolCall(name))
                    else ConversationResponse.Final("Draft based on retrieved information")
            }
            val harness = ConversationHarness(model, ScopedToolRouter(mapOf("contacts.list" to { executions++; ToolResult(true, "Contact") })),
                extension = extension { executions++ })
            assertEquals("Draft based on retrieved information", harness.run(request("Draft a note without sending it.")).response)
            assertEquals(1, executions, name)
        }
    }

    @Test fun newlyLoadedWriteToolsRemainHiddenOnFollowingModelTurns() = runTest {
        var loaded = false
        var turns = 0
        val extension = object : ConversationToolExtension {
            override suspend fun prepare(session: ScopedAgentSession) = ConversationToolSnapshot(
                refreshDefinitions = {
                    (listOf(MCP_SEARCH_TOOL) + if (loaded) listOf("mcp_read", "mcp_write") else emptyList()).associateWith {
                        RemoteToolDefinition(it, "Fixture $it", """{"type":"object"}""")
                    }
                },
                isReadOnly = { it == MCP_SEARCH_TOOL || it == "mcp_read" },
                execute = { loaded = true; ToolResult(true, "Definitions loaded") },
            )
        }
        val model = object : ConversationModel {
            override suspend fun respond(request: ConversationRequest): ConversationResponse {
                assertFalse("mcp_write" in request.context.remoteTools)
                return if (turns++ == 0) ConversationResponse.Tool(ToolCall(MCP_SEARCH_TOOL)) else {
                    assertTrue("mcp_read" in request.context.remoteTools)
                    ConversationResponse.Final("Draft: test")
                }
            }
        }
        assertEquals("Draft: test", ConversationHarness(model, ScopedToolRouter(emptyMap()), extension = extension)
            .run(request("Draft a message, but do not send it.")).response)
    }

    @Test fun draftAndSendWithoutProhibitionKeepsAuthorizedBehavior() = runTest {
        var executions = 0
        var turns = 0
        val model = object : ConversationModel {
            override suspend fun respond(request: ConversationRequest): ConversationResponse {
                assertTrue("sms.reply" in request.context.resources)
                return if (turns++ == 0) ConversationResponse.Tool(ToolCall("sms.reply")) else ConversationResponse.Final("Sent")
            }
        }
        val harness = ConversationHarness(model, ScopedToolRouter(mapOf("sms.reply" to { executions++; ToolResult(true, "Sent") })))
        assertEquals("Sent", harness.run(request("Draft and send an SMS saying test.")).response)
        assertEquals(1, executions)
    }
}
