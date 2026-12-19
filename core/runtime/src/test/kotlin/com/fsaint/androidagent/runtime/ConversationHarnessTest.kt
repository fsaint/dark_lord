package com.fsaint.androidagent.runtime

import com.fsaint.androidagent.model.AgentEvent
import com.fsaint.androidagent.model.PrincipalRole
import com.fsaint.androidagent.model.ToolCall
import com.fsaint.androidagent.model.ToolResult
import com.fsaint.androidagent.model.VerificationState
import com.fsaint.androidagent.policy.AgentContext
import com.fsaint.androidagent.policy.Principal
import com.fsaint.androidagent.policy.ScopeRegistry
import com.fsaint.androidagent.policy.ScopedToolRouter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.assertFailsWith

class ConversationHarnessTest {
    private val event = AgentEvent("e1", "user.message", "+1", 1, mapOf("body" to "hello"))
    private val session = ScopeRegistry().sessionFor(Principal("owner", "+1", PrincipalRole.OWNER), "SMS")
    private val context = AgentContext(emptySet(), emptyMap())

    @Test fun executesToolThenReturnsFinalModelResponse() = runTest {
        val model = ScriptedConversationModel(
            ConversationResponse.Tool(ToolCall("device.battery")),
            ConversationResponse.Final("Battery is 72%"),
        )
        val harness = ConversationHarness(model, router("device.battery" to { ToolResult(true, "72%", verification = VerificationState.VERIFIED) }))

        val result = harness.run(ConversationRequest(session, event, context, "hello"))

        assertEquals("Battery is 72%", result.response)
        assertEquals(2, result.turns)
        assertEquals(listOf("device.battery"), result.toolCalls.map { it.name })
    }

    @Test fun stopsAfterEightActionRoundsAndOneFinalResponseAttempt() = runTest {
        val model = RepeatingToolModel()
        val harness = ConversationHarness(model, router("device.battery" to { ToolResult(true, "72%", verification = VerificationState.VERIFIED) }))

        val result = harness.run(ConversationRequest(session, event, context, "loop"))

        assertEquals(ConversationStopReason.TURN_LIMIT, result.stopReason)
        assertEquals(9, result.turns)
        assertEquals(8, result.toolCalls.size)
    }

    @Test fun cancelledRunCanResumeFromCheckpoint() = runTest {
        val checkpoints = InMemoryConversationCheckpointStore()
        val model = ScriptedConversationModel(ConversationResponse.Tool(ToolCall("device.battery")), ConversationResponse.Final("done"))
        val harness = ConversationHarness(model, router("device.battery" to { ToolResult(true, "72%", verification = VerificationState.VERIFIED) }), checkpoints)
        harness.cancel("conversation-1", ConversationTranscript(emptyList(), 1))

        val result = harness.resume(ConversationRequest(session, event, context, "hello"), "conversation-1")

        assertEquals("done", result.response)
        assertTrue(checkpoints.load("conversation-1") == null)
    }

    @Test fun replayAfterProcessInterruptionDoesNotRepeatACompletedToolEffect() = runTest {
        val effects = InMemoryEventStore()
        var toolCalls = 0
        var interruptAfterTool = true
        val model = object : ConversationModel {
            override suspend fun respond(request: ConversationRequest): ConversationResponse = when {
                request.transcript.turns.any { it is ConversationTurn.ToolOutput } && interruptAfterTool -> {
                    interruptAfterTool = false
                    throw CancellationException("process interrupted")
                }
                request.transcript.turns.any { it is ConversationTurn.ToolOutput } -> ConversationResponse.Final("done")
                else -> ConversationResponse.Tool(ToolCall("device.battery"))
            }
        }
        val harness = ConversationHarness(
            model,
            router("device.battery" to {
                toolCalls += 1
                ToolResult(true, "72%", verification = VerificationState.VERIFIED)
            }),
            toolEffects = effects,
        )

        assertFailsWith<CancellationException> { harness.run(ConversationRequest(session, event, context, "hello")) }
        val replay = harness.run(ConversationRequest(session, event, context, "hello"))

        assertEquals(1, toolCalls)
        assertEquals("done", replay.response)
    }

    @Test fun identicalToolCallsInDifferentConversationTurnsRunIndependently() = runTest {
        val effects = InMemoryEventStore()
        var toolCalls = 0
        val harness = ConversationHarness(
            ScriptedConversationModel(
                ConversationResponse.Tool(ToolCall("device.battery")),
                ConversationResponse.Tool(ToolCall("device.battery")),
                ConversationResponse.Final("done"),
            ),
            router("device.battery" to {
                toolCalls += 1
                ToolResult(true, "$toolCalls%", verification = VerificationState.VERIFIED)
            }),
            toolEffects = effects,
        )

        val result = harness.run(ConversationRequest(session, event, context, "hello"))

        assertEquals(2, toolCalls)
        assertEquals("done", result.response)
    }

    @Test fun backgroundConversationCannotExecuteModelRequestedCameraTool() = runTest {
        var executions = 0
        val model = ScriptedConversationModel(
            ConversationResponse.Tool(ToolCall("camera.capture")),
            ConversationResponse.Final("done"),
        )
        val nonOwnerSession = ScopeRegistry().sessionFor(Principal("known", "+1", PrincipalRole.KNOWN), "SMS")
        val harness = ConversationHarness(
            model,
            router("camera.capture" to {
                executions += 1
                ToolResult(true, "image", verification = VerificationState.VERIFIED)
            }),
        )

        val result = harness.run(ConversationRequest(nonOwnerSession, event, context, "take a photo"))

        assertEquals(0, executions)
        val output = result.transcript.turns.filterIsInstance<ConversationTurn.ToolOutput>().single()
        assertEquals(com.fsaint.androidagent.model.ToolError.SCOPE_DENIED, output.result.error)
    }

    @Test fun toolFailureIsReturnedToModelInsteadOfAbortingConversation() = runTest {
        val model = ScriptedConversationModel(
            ConversationResponse.Tool(ToolCall("device.battery")),
            ConversationResponse.Final("The device tool failed."),
        )
        val harness = ConversationHarness(model, router("device.battery" to { error("device unavailable") }))

        val result = harness.run(ConversationRequest(session, event, context, "check battery"))

        assertEquals("The device tool failed.", result.response)
        val output = result.transcript.turns.filterIsInstance<ConversationTurn.ToolOutput>().single()
        assertEquals(com.fsaint.androidagent.model.ToolError.FAILED, output.result.error)
        assertTrue(output.result.recoverable)
    }

    @Test fun telegramPhotoToolReceivesCurrentChatAsRecipient() = runTest {
        var recipient: String? = null
        val model = ScriptedConversationModel(
            ConversationResponse.Tool(ToolCall("telegram.send_photo", mapOf("artifactId" to "artifact_1"))),
            ConversationResponse.Final("sent"),
        )
        val telegramSession = ScopeRegistry().sessionFor(Principal("owner", null, PrincipalRole.OWNER), "TELEGRAM")
        val harness = ConversationHarness(model, router("telegram.send_photo" to { call ->
            recipient = call.arguments["chatId"]
            ToolResult(true, "ok", verification = VerificationState.VERIFIED)
        }))

        harness.run(ConversationRequest(telegramSession, event.copy(source = "12345", payload = mapOf("sender" to "12345")), context, "send it"))

        assertEquals("12345", recipient)
    }
    @Test fun modelSuppliedChatIdIsIgnored() = runTest {
        val recipients = mutableListOf<String?>()
        val telegramSession = ScopeRegistry().sessionFor(Principal("owner", null, PrincipalRole.OWNER), "TELEGRAM")
        val send: suspend (ToolCall) -> ToolResult<*> = { call -> recipients += call.arguments["chatId"]; ToolResult(true, "ok", verification = VerificationState.VERIFIED) }
        fun model() = ScriptedConversationModel(
            ConversationResponse.Tool(ToolCall("telegram.send_photo", mapOf("artifactId" to "artifact_1", "chatId" to "999"))),
            ConversationResponse.Final("sent"),
        )

        ConversationHarness(model(), router("telegram.send_photo" to send))
            .run(ConversationRequest(telegramSession, event.copy(source = "12345", payload = mapOf("sender" to "12345")), context, "send it"))
        ConversationHarness(model(), router("telegram.send_photo" to send))
            .run(ConversationRequest(session, event, context, "send it"))

        assertEquals(listOf("12345", null), recipients)
    }

    @Test fun sendFileFindsTheVideoAStoppedJobProducedAndOnlyGoesToTheCurrentChat() = runTest {
        var sent: ToolCall? = null
        val model = ScriptedConversationModel(
            ConversationResponse.Tool(ToolCall("jobs.stop", mapOf("type" to "video"))),
            ConversationResponse.Tool(ToolCall("telegram.send_file", mapOf("chatId" to "999"))),
            ConversationResponse.Final("sent"),
        )
        val telegramSession = ScopeRegistry().sessionFor(Principal("owner", null, PrincipalRole.OWNER), "TELEGRAM")
        val harness = ConversationHarness(model, router(
            "jobs.stop" to { ToolResult(true, mapOf("status" to "COMPLETED", "artifact" to mapOf("id" to "artifact_clip", "mimeType" to "video/mp4")), verification = VerificationState.VERIFIED) },
            "telegram.send_file" to { call -> sent = call; ToolResult(true, "ok", verification = VerificationState.VERIFIED) },
        ))

        harness.run(ConversationRequest(telegramSession, event.copy(source = "12345", payload = mapOf("sender" to "12345")),
            context.copy(resources = setOf("jobs.stop", "telegram.send_file")), "stop and send it"))

        assertEquals(mapOf("chatId" to "12345", "artifactId" to "artifact_clip"), sent?.arguments)
    }

    @Test fun blankArtifactUsesPhotoCapturedThisTurn() = runTest {
        var sentArtifact: String? = null
        val photo = object : com.fsaint.androidagent.model.ArtifactRef { override val id = "artifact_new"; override val mimeType = "image/jpeg" }
        val model = ScriptedConversationModel(
            ConversationResponse.Tool(ToolCall("camera.capture")),
            ConversationResponse.Tool(ToolCall("telegram.send_photo")),
            ConversationResponse.Final("sent"),
        )
        val harness = ConversationHarness(model, router(
            "camera.capture" to { ToolResult(true, photo, verification = VerificationState.VERIFIED) },
            "telegram.send_photo" to { call -> sentArtifact = call.arguments["artifactId"]; ToolResult(true, "ok", verification = VerificationState.VERIFIED) },
        ))

        harness.run(ConversationRequest(session, event, context.copy(resources = setOf("camera.capture", "telegram.send_photo")), "take a photo and send it"))

        assertEquals("artifact_new", sentArtifact)
    }

    @Test fun blankArtifactFallsBackToCurrentRequestPhoto() = runTest {
        var sentArtifact: String? = "unset"
        val model = ScriptedConversationModel(ConversationResponse.Tool(ToolCall("telegram.send_photo")), ConversationResponse.Final("sent"))
        val harness = ConversationHarness(model, router("telegram.send_photo" to { call -> sentArtifact = call.arguments["artifactId"]; ToolResult(true, "ok", verification = VerificationState.VERIFIED) }))

        harness.run(ConversationRequest(session, event, context, "send this photo", currentArtifactId = "artifact_cur"))

        assertEquals("artifact_cur", sentArtifact)
    }
    @Test fun honestRefusalIsReturnedUnchanged() = runTest {
        val remote = object : ConversationToolExtension {
            override suspend fun prepare(session: com.fsaint.androidagent.model.ScopedAgentSession) = ConversationToolSnapshot(
                definitions = mapOf("mcp_mail_send" to com.fsaint.androidagent.policy.RemoteToolDefinition("mcp_mail_send", "Send mail", """{"type":"object"}""")),
            )
        }
        val model = ScriptedConversationModel(ConversationResponse.Final("I can't send that without a phone number."))

        val result = ConversationHarness(model, router(), extension = remote).run(ConversationRequest(session, event, context, "text my brother"))

        assertEquals("I can't send that without a phone number.", result.response)
        assertEquals(1, result.turns)
    }
}

private fun router(vararg tools: Pair<String, suspend (ToolCall) -> ToolResult<*>>) = ScopedToolRouter(
    tools.associate { (name, handler) -> name to { call -> handler(call).asAny() } },
)

private fun ToolResult<*>.asAny() = ToolResult(success, payload as Any?, error, recoverable, verification)

private class ScriptedConversationModel(private vararg val responses: ConversationResponse) : ConversationModel {
    private var index = 0
    override suspend fun respond(request: ConversationRequest): ConversationResponse = responses[index++]
}

private class RepeatingToolModel : ConversationModel {
    override suspend fun respond(request: ConversationRequest) = ConversationResponse.Tool(ToolCall("device.battery"))
}
