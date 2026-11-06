package com.fsaint.androidagent.runtime

import com.fsaint.androidagent.model.AgentEvent
import com.fsaint.androidagent.model.ScopedAgentSession
import com.fsaint.androidagent.model.ToolCall
import com.fsaint.androidagent.model.ToolResult
import com.fsaint.androidagent.policy.AgentContext
import com.fsaint.androidagent.policy.ScopedToolRouter
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/** A model-facing request. The transcript is intentionally bounded by the harness. */
data class ConversationRequest(
    val session: ScopedAgentSession,
    val event: AgentEvent,
    val context: AgentContext,
    val userText: String,
    val transcript: ConversationTranscript = ConversationTranscript(),
    val image: ConversationImage? = null,
    val priorMessages: List<PriorMessage> = emptyList(),
    val chatImages: List<ConversationImage> = emptyList(),
    val historyNotice: String = "",
    val onToolResult: (suspend (Int, ToolCall, ToolResult<Any>) -> Unit)? = null,
    val groundingNotice: String = "",
    val allowTools: Boolean = true,
    /** The photo this request is about (newly captured or explicitly selected), if any. */
    val currentArtifactId: String? = null,
)

/** A bounded image captured or selected by an explicit foreground user action. */
data class ConversationImage(
    val mimeType: String,
    val bytes: ByteArray,
    val label: String? = null,
) {
    init {
        require(mimeType.startsWith("image/")) { "Conversation images must use an image MIME type" }
        require(bytes.isNotEmpty()) { "Conversation images must not be empty" }
    }
}

sealed interface ConversationResponse {
    data class Tool(val call: ToolCall, val callId: String? = null, val argumentsJson: String? = null) : ConversationResponse
    data class Final(val text: String) : ConversationResponse
}

sealed interface ConversationTurn {
    data class AssistantTool(val call: ToolCall, val callId: String? = null, val argumentsJson: String? = null) : ConversationTurn
    data class ToolOutput(val call: ToolCall, val result: ToolResult<Any>, val callId: String? = null) : ConversationTurn
    data class AssistantFinal(val text: String) : ConversationTurn
}

data class ConversationTranscript(val turns: List<ConversationTurn> = emptyList(), val nextTurn: Int = 0)

interface ConversationModel {
    suspend fun respond(request: ConversationRequest): ConversationResponse
}

interface ConversationCheckpointStore {
    suspend fun save(id: String, transcript: ConversationTranscript)
    suspend fun load(id: String): ConversationTranscript?
    suspend fun remove(id: String)
}

class InMemoryConversationCheckpointStore : ConversationCheckpointStore {
    private val entries = mutableMapOf<String, ConversationTranscript>()
    override suspend fun save(id: String, transcript: ConversationTranscript) { entries[id] = transcript }
    override suspend fun load(id: String): ConversationTranscript? = entries[id]
    override suspend fun remove(id: String) { entries.remove(id) }
}

enum class ConversationStopReason { FINAL_RESPONSE, TURN_LIMIT, CAPABILITY_UNVERIFIED }

data class ConversationResult(
    val response: String?,
    val transcript: ConversationTranscript,
    val turns: Int,
    val toolCalls: List<ToolCall>,
    val stopReason: ConversationStopReason,
)

class ConversationHarness(
    private val model: ConversationModel,
    private val tools: ScopedToolRouter,
    private val checkpoints: ConversationCheckpointStore = InMemoryConversationCheckpointStore(),
    private val maxTurns: Int = MAX_TURNS,
    private val toolEffects: EventStore? = null,
    private val extension: ConversationToolExtension? = null,
) {
    init { require(maxTurns in 1..MAX_TURNS) }

    suspend fun run(request: ConversationRequest): ConversationResult = execute(request, request.transcript)

    suspend fun cancel(conversationId: String, transcript: ConversationTranscript) {
        checkpoints.save(conversationId, transcript.copy(nextTurn = transcript.nextTurn.coerceIn(0, maxTurns)))
    }

    suspend fun resume(request: ConversationRequest, conversationId: String): ConversationResult {
        val saved = checkpoints.load(conversationId) ?: return run(request)
        return try { execute(request.copy(transcript = saved), saved) } finally { checkpoints.remove(conversationId) }
    }

    private suspend fun execute(original: ConversationRequest, starting: ConversationTranscript): ConversationResult {
        val draftOnly = DRAFT_WORD.containsMatchIn(original.userText) && SEND_PROHIBITION.containsMatchIn(original.userText)
        val phoneResources = original.context.resources.filterTo(linkedSetOf()) { !draftOnly || PhoneToolContracts.isReadOnly(it) }
        val draftNotice = if (draftOnly) DRAFT_ONLY_GUIDANCE else ""
        val remote = try { extension?.prepare(original.session) ?: ConversationToolSnapshot() }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { ConversationToolSnapshot(inventory = listOf("MCP discovery unavailable. Phone tools remain available.")) }
        fun isReadOnlyTool(name: String): Boolean = if (name in PhoneToolContracts.ids) PhoneToolContracts.isReadOnly(name)
            else name == MCP_SEARCH_TOOL || name == MCP_INVENTORY_TOOL || remote.isReadOnly(name)
        val capacity = (128 - phoneResources.mapNotNull(PhoneToolContracts::definition).size).coerceAtLeast(0)
        suspend fun currentDefinitions() = try {
            (remote.refreshDefinitions?.invoke(capacity)
                ?: remote.definitions.entries.take(capacity).associate { it.toPair() })
                .filterKeys { !draftOnly || isReadOnlyTool(it) }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { emptyMap() }
        // Search only changes the scoped local catalog. Restore it after a checkpoint without
        // replaying remote actions or trusting definitions from a previous authorization state.
        if (remote.refreshDefinitions != null) {
            currentDefinitions()
            starting.turns.filterIsInstance<ConversationTurn.ToolOutput>()
                .filter { it.call.name == MCP_SEARCH_TOOL && it.result.success }
                .forEach { output ->
                    try { remote.execute(output.call) }
                    catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { /* Fail closed; a later refresh supplies only current definitions. */ }
                }
        }
        var definitions = currentDefinitions()
        var request = original.copy(context = original.context.copy(resources = phoneResources, remoteTools = definitions, mcpInventory = remote.inventory))
        var transcript = starting
        var groundingNotice = listOf(original.groundingNotice, draftNotice).filter(String::isNotBlank).joinToString("\n")
        var correctedAccessDenial = false
        val calls = transcript.turns.filterIsInstance<ConversationTurn.AssistantTool>().map { it.call }.toMutableList()
        while (transcript.nextTurn < maxTurns) {
            currentCoroutineContext().ensureActive()
            definitions = currentDefinitions()
            request = request.copy(context = request.context.copy(remoteTools = definitions))
            var response = model.respond(request.copy(transcript = transcript, groundingNotice = groundingNotice,
                priorMessages = if (correctedAccessDenial) CapabilityGrounding.correctionHistory(request.priorMessages) else request.priorMessages))
            currentCoroutineContext().ensureActive()
            if (response is ConversationResponse.Final && definitions.keys.any { it != MCP_INVENTORY_TOOL } &&
                (CapabilityGrounding.unverifiedDenial(response.text, transcript) || CapabilityGrounding.unverifiedAccessClaim(response.text, transcript))) {
                if (correctedAccessDenial) {
                    transcript = transcript.copy(turns = transcript.turns + ConversationTurn.AssistantFinal(CapabilityGrounding.UNVERIFIED), nextTurn = transcript.nextTurn + 1)
                    return ConversationResult(CapabilityGrounding.UNVERIFIED, transcript, transcript.nextTurn, calls, ConversationStopReason.CAPABILITY_UNVERIFIED)
                }
                correctedAccessDenial = true
                groundingNotice = listOf(groundingNotice, CapabilityGrounding.CORRECTION).filter(String::isNotBlank).joinToString("\n")
                // Only app-backed read-only inventory is automatic. All task actions still require
                // model selection, the original user request, and the existing scope/effect checks.
                if (MCP_INVENTORY_TOOL in definitions && transcript.turns.filterIsInstance<ConversationTurn.ToolOutput>().none { it.call.name == MCP_INVENTORY_TOOL || it.call.name == MCP_SEARCH_TOOL }) {
                    response = ConversationResponse.Tool(ToolCall(MCP_INVENTORY_TOOL))
                } else {
                    transcript = transcript.copy(nextTurn = transcript.nextTurn + 1)
                    continue
                }
            }
            when (response) {
                is ConversationResponse.Final -> {
                    transcript = transcript.copy(
                        turns = transcript.turns + ConversationTurn.AssistantFinal(response.text),
                        nextTurn = transcript.nextTurn + 1,
                    )
                    return ConversationResult(response.text, transcript, transcript.nextTurn, calls, ConversationStopReason.FINAL_RESPONSE)
                }
                is ConversationResponse.Tool -> {
                    if (draftOnly && !isReadOnlyTool(response.call.name)) {
                        val blocked = ToolResult<Any>(false, payload = DRAFT_ONLY_GUIDANCE,
                            error = com.fsaint.androidagent.model.ToolError.SCOPE_DENIED, recoverable = false)
                        // Enforce the explicit request constraint before effects are reserved or any
                        // handler runs, including script/job bridges and model-invented tool names.
                        withContext(NonCancellable) { request.onToolResult?.invoke(transcript.nextTurn, response.call, blocked) }
                        currentCoroutineContext().ensureActive()
                        transcript = transcript.copy(turns = transcript.turns +
                            ConversationTurn.AssistantTool(response.call, response.callId, response.argumentsJson) +
                            ConversationTurn.ToolOutput(response.call, blocked, response.callId), nextTurn = transcript.nextTurn + 1)
                        continue
                    }
                    val priorResult = transcript.turns.asReversed()
                        .filterIsInstance<ConversationTurn.ToolOutput>()
                        .firstOrNull { it.call == response.call }
                    val failures = transcript.turns.filterIsInstance<ConversationTurn.ToolOutput>()
                        .count { it.call == response.call && !it.result.success }
                    if (priorResult != null && !priorResult.result.success &&
                        (!priorResult.result.recoverable || failures >= 2 || !(PhoneToolContracts.isReadOnly(response.call.name) || remote.isReadOnly(response.call.name)))) {
                        val blocked = ToolResult<Any>(false,
                            payload = "This identical request cannot be retried safely or its retry budget is exhausted. Choose another approach or explain the observed failure.",
                            error = priorResult.result.error, recoverable = false)
                        transcript = transcript.copy(turns = transcript.turns +
                            ConversationTurn.AssistantTool(response.call, response.callId, response.argumentsJson) +
                            ConversationTurn.ToolOutput(response.call, blocked, response.callId), nextTurn = transcript.nextTurn + 1)
                        continue
                    }
                    calls += response.call
                    currentCoroutineContext().ensureActive()
                    val executionCall = response.call.withConversationBindings(request, transcript)
                    val turn = transcript.nextTurn
                    val result: ToolResult<Any> = when (val effect = toolEffects?.reserveToolEffect(request.event.id, executionCall, turn)) {
                        is ToolEffectReservation.Completed -> {
                            // Reload the scoped local catalog after a crash; never replay a remote action.
                            if (executionCall.name == MCP_SEARCH_TOOL && executionCall.name in definitions && effect.result.success) {
                                remote.execute(executionCall)
                            } else effect.result
                        }
                        ToolEffectReservation.Pending -> ToolResult<Any>(false, error = com.fsaint.androidagent.model.ToolError.FAILED, recoverable = true)
                        ToolEffectReservation.Reserved, null -> {
                            // A capability must not be able to abort the whole conversation.
                            // Return failures to the model so it can explain or recover.
                            val executed = runCatching {
                                if (executionCall.name in definitions) remote.execute(executionCall)
                                else tools.execute(request.session, executionCall)
                            }
                                .getOrElse {
                                    if (it is CancellationException) {
                                        withContext(NonCancellable) { request.onToolResult?.invoke(turn, executionCall,
                                            ToolResult(false, payload = "Interrupted while executing; outcome unknown. Do not automatically retry.", error = com.fsaint.androidagent.model.ToolError.FAILED)) }
                                        throw it
                                    }
                                    ToolResult(false, error = com.fsaint.androidagent.model.ToolError.FAILED, recoverable = true)
                                }
                            withContext(NonCancellable) { toolEffects?.completeToolEffect(
                                request.event.id,
                                executionCall,
                                turn,
                                executed,
                            ) }
                            executed
                        }
                    }
                    withContext(NonCancellable) { request.onToolResult?.invoke(turn, executionCall, result) }
                    currentCoroutineContext().ensureActive()
                    transcript = transcript.copy(
                        turns = transcript.turns + ConversationTurn.AssistantTool(response.call, response.callId, response.argumentsJson) + ConversationTurn.ToolOutput(response.call, result, response.callId),
                        nextTurn = transcript.nextTurn + 1,
                    )
                }
            }
        }
        val summary = model.respond(request.copy(transcript = transcript, allowTools = false,
            groundingNotice = "$groundingNotice\nThe action budget is exhausted. Use the recorded results to explain what completed and what remains. Do not claim unfinished work succeeded."))
        val text = (summary as? ConversationResponse.Final)?.text
            ?: "I couldn't complete the request within the tool-call limit. The last tool result may indicate what needs attention."
        return ConversationResult(
            text,
            transcript.copy(turns = transcript.turns + ConversationTurn.AssistantFinal(text), nextTurn = transcript.nextTurn + 1),
            transcript.nextTurn + 1,
            calls,
            ConversationStopReason.TURN_LIMIT,
        )
    }

    private companion object {
        const val MAX_TURNS = 8
        val DRAFT_WORD = Regex("(?i)\\bdraft\\b")
        val SEND_PROHIBITION = Regex("(?i)\\b(?:do\\s+not\\s+send|don['’]t\\s+send|without\\s+sending)\\b")
        const val DRAFT_ONLY_GUIDANCE = "The user explicitly requested a draft without sending. Use read-only retrieval if needed and return the draft text in your final reply. Do not send messages, execute scripts or jobs, or perform other side effects."
    }
}

/**
 * The app, not the model, decides where a Telegram photo goes and which photo "it" refers to:
 * the destination is the current Telegram chat (or the configured owner chat elsewhere), and a
 * missing artifact id means the image produced earlier in this request or the request's photo.
 */
private fun ToolCall.withConversationBindings(request: ConversationRequest, transcript: ConversationTranscript): ToolCall {
    if (name != "telegram.send_photo") return this
    val bound = arguments.toMutableMap()
    bound.remove("chatId")
    if (request.session.channel.uppercase() == "TELEGRAM") {
        val recipient = request.event.payload["sender"]?.takeIf(String::isNotBlank) ?: request.event.source
        if (recipient.isNotBlank()) bound["chatId"] = recipient
    }
    if (bound["artifactId"].isNullOrBlank()) {
        val producedThisRequest = transcript.turns.asReversed()
            .filterIsInstance<ConversationTurn.ToolOutput>()
            .firstNotNullOfOrNull { output ->
                (output.result.payload as? com.fsaint.androidagent.model.ArtifactRef)
                    ?.takeIf { output.result.success && it.mimeType.startsWith("image/") }?.id
            }
        val chosen = producedThisRequest ?: request.currentArtifactId
        if (chosen != null) bound["artifactId"] = chosen else bound.remove("artifactId")
    }
    return copy(arguments = bound)
}
