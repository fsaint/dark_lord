package com.fsaint.androidagent.runtime

import kotlinx.coroutines.*
import kotlinx.serialization.json.*

/** Coordinates durable user turns without conflating history with the per-request tool loop. */
class ChatTurnCoordinator(
    private val store: ChatStore,
    private val readImage: suspend (String) -> ConversationImage?,
    private val retain: suspend (Pair<String, String>) -> Unit,
    private val release: suspend (Pair<String, String>) -> Unit,
    private val runModel: suspend (ConversationRequest) -> ConversationResult,
) {
    suspend fun run(request: ConversationRequest, chatId: String, artifactId: String? = null, selectedArtifactId: String? = null, preparedPhoto: Boolean = false, current: () -> Boolean = { true }): ConversationResult {
        val ownerId = request.session.principalId
        val id = request.event.id
        fun checkCurrent() { if (!current()) throw CancellationException("Interaction superseded") }
        checkCurrent()
        val previous = store.messages(ownerId, chatId)
        var resumed = false
        store.request(ownerId, id)?.let {
            require(it.chatId == chatId) { "Request belongs to another chat" }
            if (!preparedPhoto) {
                previous.firstOrNull { message -> message.requestId == id && message.role == "assistant" }?.let { answer -> return replayed(answer.text) }
                if (it.state == "INTERRUPTED" && request.session.channel in INBOX_CHANNELS) {
                    // The inbox presents the same message again after a restart or stop. Answer it only if nothing can happen twice.
                    resumed = withContext(NonCancellable) { store.resume(ownerId, id) }
                    if (!resumed) return replayed(INTERRUPTED_TEXT)
                } else return replayed(previous.lastOrNull { message -> message.requestId == id && message.role == "status" }?.text ?: "That request has already been handled.")
            }
        }
        // Validate selection before adding input. Newly captured images are attached by trusted app code.
        ChatContext.select(previous, selectedArtifactId)
        val began = if (resumed) true else if (preparedPhoto) {
            val prepared = requireNotNull(store.request(ownerId, id))
            require(prepared.source == "CAPTURE" && prepared.state == "RUNNING" && artifactId != null && previous.any { it.requestId == id && it.artifactId == artifactId })
            true
        } else withContext(NonCancellable) {
            checkCurrent()
            artifactId?.let { retain(it to id) }
            try { store.begin(ownerId, chatId, id, request.userText, request.session.channel, artifactId,
                supersede = request.session.channel in setOf("VOICE", "CAPTURE"), current = current) }
            catch (error: Exception) { artifactId?.let { release(it to id) }; throw error }
        }
        if (!began) {
            val saved = store.messages(ownerId, chatId)
            if (artifactId != null && saved.none { it.requestId == id && it.artifactId == artifactId }) withContext(NonCancellable) { release(artifactId to id) }
            return replayed(saved.firstOrNull { it.requestId == id && it.role == "assistant" }?.text ?: "That request has already been handled.")
        }
        try {
            currentCoroutineContext().ensureActive()
            checkCurrent()
            // Admission excludes concurrent requests. Reload now so a completion racing admission is included.
            val preceding = store.messages(ownerId, chatId).filter { it.requestId != id }
            val context = ChatContext.select(preceding + listOfNotNull(artifactId?.let { ChatMessage("current", id, Long.MAX_VALUE, "attachment", "", it) }), selectedArtifactId)
            var imageBytes = 0L
            var imageCount = 0
            val notices = mutableListOf<String>()
            if (context.omitted) notices += "Some older messages or photos are omitted from this bounded context."
            // The current photo is loaded first so an older selected photo can never crowd it out.
            val ordered = (listOfNotNull(artifactId) + context.artifactIds).distinct()
            val images = ordered.mapNotNull { imageId ->
                val image = readImage(imageId)
                if (image == null || imageBytes + image.bytes.size > ImageBudget.MAX_BYTES || imageCount >= ImageBudget.MAX_IMAGES) {
                    notices += "Photo $imageId is unavailable in this request. Do not claim to see it."
                    null
                } else {
                    imageBytes += image.bytes.size
                    imageCount += 1
                    val label = when (imageId) {
                        artifactId -> "New photo captured for the current request: $imageId"
                        selectedArtifactId -> "Previously captured photo explicitly selected for reference: $imageId"
                        else -> "Previously captured chat photo for reference when relevant: $imageId"
                    }
                    imageId to image.copy(label = label)
                }
            }.toMap()
            val result = withTimeout(ImageBudget.CHAT_TURN_TIMEOUT_MS) {
                runModel(request.copy(
                    transcript = ConversationTranscript(), image = artifactId?.let { images[it] },
                    currentArtifactId = artifactId ?: selectedArtifactId,
                    priorMessages = context.messages, chatImages = images.filterKeys { it != artifactId }.values.toList(), historyNotice = notices.joinToString("\n"),
                    onToolResult = { index, call, result -> withContext(NonCancellable) {
                        store.recordTool(ownerId, id, index.toString(), buildJsonObject {
                            put("execution", "$id:$index".take(160)); put("tool", call.name.take(128))
                            put("success", result.success); put("verification", result.verification.name)
                            put("error", result.error?.name); put("result", result.payload?.toString()?.take(1024))
                            put("arguments", call.arguments.toString().take(512))
                        }.toString())
                    } },
                ))
            }
            currentCoroutineContext().ensureActive()
            checkCurrent()
            val text = result.response?.takeIf { it.isNotBlank() } ?: error("Empty model answer")
            withContext(NonCancellable) { store.finish(ownerId, id, text, "COMPLETE") }
            return result.copy(response = text)
        } catch (error: Exception) {
            val state = if (error is CancellationException && error !is TimeoutCancellationException) "INTERRUPTED" else "FAILED"
            withContext(NonCancellable) {
                store.finish(ownerId, id, if (state == "FAILED") failureText(error) else "", state)
            }
            throw error
        }
    }

    private companion object {
        /** Only these redeliver; a cancelled voice or photo turn was superseded on purpose. */
        val INBOX_CHANNELS = setOf("SMS", "TELEGRAM")
        const val INTERRUPTED_TEXT = "I was interrupted while working on your last message and can't tell whether the last action finished, so I did not repeat it. Tell me if you want me to try again."
    }

    private fun replayed(text: String) = ConversationResult(text, ConversationTranscript(), 0, emptyList(), ConversationStopReason.FINAL_RESPONSE)

    private fun failureText(error: Exception): String {
        plainModelFailure(error)?.let { return it }
        val detail = (error as? OpenAiProviderException)?.detail
        return if (detail != null && detail.startsWith("model ")) "The configured model is unavailable ($detail). Change the model in Settings."
            else "Could not finish this request. Check connectivity and try again; any saved photo is still in this chat."
    }
}
