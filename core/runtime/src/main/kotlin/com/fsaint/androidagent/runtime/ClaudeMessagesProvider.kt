package com.fsaint.androidagent.runtime

import com.fsaint.androidagent.model.ToolError
import com.fsaint.androidagent.policy.AgentContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.serialization.json.*
import java.util.Base64

const val CLAUDE_PROVIDER = "Claude"
const val CLAUDE_KEY_PREFIX = "sk-ant-"
const val DEFAULT_CLAUDE_MODEL = "claude-opus-5-5"

fun isValidClaudeModelId(id: String): Boolean = Regex("^claude-[a-z0-9.\\-]{1,57}$").matches(id)

/** Models before 4.6 reject adaptive thinking and effort. */
internal fun supportsAdaptiveThinking(model: String): Boolean = !Regex("^claude-(3|(opus|sonnet|haiku)-4(-[015])?(-[0-9]{8})?$)").containsMatchIn(model)

/** Models whose declined requests Anthropic can answer with another Claude model. */
private fun supportsRefusalFallback(model: String): Boolean = Regex("^claude-(fable-5|opus-5|sonnet-5-5)").containsMatchIn(model)

/**
 * Answers through Anthropic's Messages API. Raw HTTP, like the OpenAI client: the official SDK adds a 56 MB jar
 * to an app that ships without shrinking.
 */
class ClaudeHttpClient(
    private val transport: OpenAiHttpTransport,
    private val keyProvider: OpenAiApiKeyProvider,
    private val model: () -> String = { DEFAULT_CLAUDE_MODEL },
    private val endpoint: String = "https://api.anthropic.com/v1/messages",
    private val timeoutMillis: Long = 120_000,
    private val maxBodyBytes: Int = 16 * 1024 * 1024,
) : ConversationModel {
    override suspend fun respond(request: ConversationRequest): ConversationResponse {
        val model = model()
        val response = send(model, requestBody(model, request))
        return try { parse(response, request.context) }
        catch (error: OpenAiProviderException) { throw error }
        catch (_: IllegalArgumentException) { throw failure(ToolError.NOT_FOUND, "unreadable response") }
    }

    private suspend fun send(model: String, body: String): String {
        if (body.toByteArray().size > maxBodyBytes) throw failure(ToolError.NETWORK_ERROR, "request too large")
        val key = runCatching { keyProvider.apiKey() }
            .getOrElse { if (it is CancellationException) throw it; throw failure(ToolError.PERMISSION_REQUIRED, NO_KEY_DETAIL) }
            .filterNot(Char::isWhitespace)
        if (!key.startsWith(CLAUDE_KEY_PREFIX) || key.length > 512 || key.any { it.code !in 0x21..0x7e }) {
            throw failure(ToolError.PERMISSION_REQUIRED, "invalid API key")
        }
        val betas = buildList {
            if (supportsAdaptiveThinking(model)) add("thinking-binding-controls-2026-08-01")
            if (supportsRefusalFallback(model)) add("server-side-fallback-2026-07-01")
        }
        val headers = buildMap {
            put("x-api-key", key)
            put("anthropic-version", "2026-10-21")
            if (betas.isNotEmpty()) put("anthropic-beta", betas.joinToString(","))
        }
        var attempt = 0
        while (true) {
            val response = runCatching { transport.execute(OpenAiHttpRequest(endpoint, "", body, timeoutMillis, headers)) }
                .getOrElse {
                    if (it is CancellationException) throw it
                    throw failure(ToolError.NETWORK_ERROR, listOfNotNull(it::class.simpleName, it.message?.take(160)).joinToString(": "))
                }
            if (response.status in 200..299) return response.body
            val wait = response.retryAfterSeconds?.times(1_000) ?: RETRY_DELAYS_MS.getOrNull(attempt)
            if (response.status in RETRYABLE && attempt < RETRY_DELAYS_MS.size && wait != null && wait in 0..MAX_RETRY_WAIT_MS) {
                attempt += 1
                delay(wait)
                continue
            }
            val errorType = runCatching { Json.parseToJsonElement(response.body).jsonObject["error"]?.jsonObject?.get("type")?.jsonPrimitive?.contentOrNull }.getOrNull()
            if (response.status == 404 && errorType == "not_found_error") throw failure(ToolError.NOT_FOUND, "model $model unavailable")
            throw failure(
                if (response.status == 401 || response.status == 403) ToolError.PERMISSION_REQUIRED else ToolError.NETWORK_ERROR,
                "HTTP ${response.status}: ${response.body.replace(Regex("\\s+"), " ").take(1000)}",
            )
        }
    }

    private fun parse(body: String, context: AgentContext): ConversationResponse {
        val root = Json.parseToJsonElement(body).jsonObject
        val content = root["content"] as? JsonArray ?: JsonArray(emptyList())
        val stop = root["stop_reason"]?.jsonPrimitive?.contentOrNull
        // Check this first: a declined or cut-off reply can hold half a tool call, which must never run.
        if (stop == "refusal") return ConversationResponse.Final("Claude declined to help with that request.")
        fun JsonObject.type() = this["type"]?.jsonPrimitive?.contentOrNull
        val blocks = content.map { it.jsonObject }
        if (stop == "tool_use") blocks.lastOrNull { it.type() == "tool_use" }?.let { call ->
            val args = call["input"] as? JsonObject ?: JsonObject(emptyMap())
            return ConversationResponse.Tool(
                modelToolCall(call.getValue("name").jsonPrimitive.content, args, context),
                call.getValue("id").jsonPrimitive.content, args.toString(), content.toString(),
            )
        }
        val text = blocks.filter { it.type() == "text" }.joinToString("") { it["text"]?.jsonPrimitive?.contentOrNull.orEmpty() }.trim()
        if (text.isEmpty()) throw failure(ToolError.NOT_FOUND, "empty answer (${stop ?: "no stop reason"})")
        return ConversationResponse.Final(text)
    }

    private fun requestBody(model: String, request: ConversationRequest): String {
        val images = listOfNotNull(request.image) + request.chatImages
        require(images.size <= 2 && images.sumOf { it.bytes.size.toLong() } <= 8_000_000) { "Image context exceeds limit" }
        val context = request.context
        val channel = request.session.channel
        return buildJsonObject {
            put("model", model)
            put("max_tokens", 16_000)
            putJsonObject("cache_control") { put("type", "ephemeral") }
            if (supportsAdaptiveThinking(model)) {
                putJsonObject("thinking") {
                    put("type", "adaptive")
                    // Loading MCP tools mid-request changes the tool list, which voids earlier reasoning. Drop it, don't fail.
                    putJsonObject("block_binding") { put("prefix_mismatch_behavior", "drop_block") }
                }
                // Spoken turns are latency-bound; trade reasoning depth for a faster reply.
                putJsonObject("output_config") { put("effort", if (channel in setOf("VOICE", "CAPTURE")) "low" else "medium") }
            }
            if (supportsRefusalFallback(model)) put("fallbacks", "default")
            put("system", modelInstructions(request.event, context, channel, request.groundingNotice))
            val tools = modelTools(context)
            if (tools.isNotEmpty()) {
                putJsonArray("tools") {
                    tools.forEach { definition -> addJsonObject {
                        put("name", definition.name); put("description", definition.description)
                        put("input_schema", Json.parseToJsonElement(definition.inputSchema))
                    } }
                }
                putJsonObject("tool_choice") {
                    // The harness runs one tool per step.
                    if (request.allowTools) { put("type", "auto"); put("disable_parallel_tool_use", true) } else put("type", "none")
                }
            }
            put("messages", messages(request))
        }.toString()
    }

    private fun messages(request: ConversationRequest): JsonArray = buildJsonArray {
        fun message(role: String, blocks: List<JsonObject>) {
            if (blocks.isNotEmpty()) addJsonObject { put("role", role); put("content", JsonArray(blocks)) }
        }
        // Saved images are background context, not attachments to the latest user request.
        if (request.chatImages.isNotEmpty()) message("user", text(CHAT_IMAGES_NOTICE) + request.chatImages.flatMap(::image))
        val prior = request.priorMessages.filter { it.text.isNotBlank() }
        // A conversation must open with the user, but bounded history can start at a reply.
        if (request.chatImages.isEmpty() && prior.firstOrNull()?.role == "assistant") message("user", text("(Earlier messages omitted.)"))
        prior.forEach {
            require(it.role == "user" || it.role == "assistant")
            message(it.role, text(it.text))
        }
        if (request.context.remoteTools.isNotEmpty()) message("user", text(capabilityCatalog(request.context)))
        message("user", text(request.userText) + text(request.historyNotice) + listOfNotNull(request.image).flatMap(::image))
        toolHistory(request.transcript.turns).forEach(::add)
    }

    private fun text(value: String): List<JsonObject> =
        if (value.isBlank()) emptyList() else listOf(buildJsonObject { put("type", "text"); put("text", value) })

    private fun image(picture: ConversationImage): List<JsonObject> = text(picture.label.orEmpty()) + buildJsonObject {
        put("type", "image")
        putJsonObject("source") {
            put("type", "base64"); put("media_type", picture.mimeType)
            put("data", Base64.getEncoder().encodeToString(picture.bytes))
        }
    }

    /**
     * Reuses the OpenAI history pairing (including its repair of interrupted calls) and only changes the format.
     * Calls Claude made go back exactly as they came; calls OpenAI made earlier in this request are rebuilt.
     */
    private fun toolHistory(turns: List<ConversationTurn>): List<JsonObject> {
        val originals = turns.filterIsInstance<ConversationTurn.AssistantTool>()
            .mapNotNull { turn -> turn.claudeContent?.let { turn.callId to Json.parseToJsonElement(it) } }.toMap()
        return nativeToolHistory(turns).map { record ->
            val id = record["call_id"]?.jsonPrimitive?.contentOrNull
            when (record["type"]?.jsonPrimitive?.contentOrNull) {
                "function_call" -> buildJsonObject {
                    put("role", "assistant")
                    put("content", originals[id] ?: buildJsonArray { addJsonObject {
                        put("type", "tool_use"); put("id", id); put("name", record.getValue("name"))
                        put("input", Json.parseToJsonElement(record.getValue("arguments").jsonPrimitive.content).jsonObject)
                    } })
                }
                "function_call_output" -> buildJsonObject {
                    val output = record.getValue("output").jsonPrimitive.content
                    put("role", "user")
                    putJsonArray("content") { addJsonObject {
                        put("type", "tool_result"); put("tool_use_id", id); put("content", output)
                        if (Json.parseToJsonElement(output).jsonObject["success"]?.jsonPrimitive?.booleanOrNull == false) put("is_error", true)
                    } }
                }
                else -> record
            }
        }
    }

    private fun failure(error: ToolError, detail: String) = OpenAiProviderException(error, detail, CLAUDE_PROVIDER)

    private companion object {
        val RETRYABLE = setOf(408, 409, 429, 500, 502, 503, 504, 529)
        val RETRY_DELAYS_MS = listOf(1_000L, 3_000L)
        const val MAX_RETRY_WAIT_MS = 10_000L
    }
}

/**
 * Asks each model in order until one answers, so one provider's outage or empty balance does not silence the phone.
 * When all fail, the owner hears about the first: the one they chose.
 */
class FallbackConversationModel(
    private val onFallback: (OpenAiProviderException) -> Unit = {},
    private val models: suspend () -> List<ConversationModel>,
) : ConversationModel {
    override suspend fun respond(request: ConversationRequest): ConversationResponse {
        val candidates = models()
        var first: OpenAiProviderException? = null
        candidates.forEachIndexed { index, model ->
            try { return model.respond(request) }
            catch (error: OpenAiProviderException) {
                if (first == null) first = error
                if (index < candidates.lastIndex) onFallback(error)
            }
        }
        throw checkNotNull(first) { "No model configured" }
    }
}
