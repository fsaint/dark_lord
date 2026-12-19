package com.fsaint.androidagent

import com.fsaint.androidagent.artifacts.ArtifactStore
import com.fsaint.androidagent.model.ToolCall
import com.fsaint.androidagent.model.ToolError
import com.fsaint.androidagent.model.ToolResult
import com.fsaint.androidagent.model.VerificationState
import com.fsaint.androidagent.runtime.TelegramBotTokenProvider
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** Sends saved photos, videos, recordings and documents to Telegram without exposing local paths to the agent. */
class TelegramFileSender(
    private val tokenProvider: TelegramBotTokenProvider,
    private val artifacts: ArtifactStore,
    private val apiBaseUrl: String = "https://api.telegram.org",
    private val sendText: suspend (chatId: String, text: String) -> Unit = { _, _ -> },
    private val ownerChatId: () -> String?,
) : RecordingDelivery {
    fun handlers(): Map<String, suspend (ToolCall) -> ToolResult<Any>> = mapOf(
        "telegram.send_photo" to { call -> sendArtifact(call, imagesOnly = true) },
        "telegram.send_file" to { call -> sendArtifact(call, imagesOnly = false) },
    )

    override suspend fun problem(): String? = when {
        ownerChatId().isNullOrBlank() -> NO_CHAT
        runCatching { tokenProvider.apiToken() }.isFailure -> NO_TOKEN
        else -> null
    }

    override suspend fun send(artifactId: String): ToolResult<Any> = sendArtifact(ToolCall("telegram.send_file", mapOf("artifactId" to artifactId)), imagesOnly = false)

    override suspend fun tell(text: String) { ownerChatId()?.takeIf(String::isNotBlank)?.let { sendText(it, text) } }

    private suspend fun sendArtifact(call: ToolCall, imagesOnly: Boolean): ToolResult<Any> {
        val noun = if (imagesOnly) "Photo" else "File"
        // chatId is supplied by the conversation harness, never by the model.
        val artifactId = call.arguments["artifactId"].orEmpty()
        val chatId = call.arguments["chatId"]?.takeIf(String::isNotBlank) ?: ownerChatId()
        if (chatId.isNullOrBlank()) return ToolResult(false, payload = NO_CHAT, error = ToolError.PERMISSION_REQUIRED)
        if (artifactId.isBlank()) return ToolResult(false, payload = "Specify which ${noun.lowercase()} to send by artifactId.", error = ToolError.NOT_FOUND)
        val (info, file) = artifacts.file(artifactId)
            ?: return ToolResult(false, payload = "$noun $artifactId is not available.", error = ToolError.NOT_FOUND)
        if (imagesOnly && !info.mimeType.startsWith("image/")) return ToolResult(false, payload = "That is not a photo. Use telegram.send_file.", error = ToolError.SCOPE_DENIED)
        return upload(chatId, Upload.forMimeType(info.mimeType), info.mimeType, file)
    }

    private suspend fun upload(chatId: String, kind: Upload, mimeType: String, file: File): ToolResult<Any> = withContext(Dispatchers.IO) {
        val token = runCatching { tokenProvider.apiToken() }.getOrElse { return@withContext ToolResult(false, payload = NO_TOKEN, error = ToolError.PERMISSION_REQUIRED) }
        val boundary = "DarkLord-${UUID.randomUUID()}"
        val streaming = if (kind == Upload.VIDEO) "--$boundary\r\nContent-Disposition: form-data; name=\"supports_streaming\"\r\n\r\ntrue\r\n" else ""
        val prefix = ("--$boundary\r\nContent-Disposition: form-data; name=\"chat_id\"\r\n\r\n$chatId\r\n" + streaming +
            "--$boundary\r\nContent-Disposition: form-data; name=\"${kind.field}\"; filename=\"dark-lord.${extension(mimeType)}\"\r\n" +
            "Content-Type: $mimeType\r\n\r\n").toByteArray()
        val suffix = "\r\n--$boundary--\r\n".toByteArray()
        var connection: HttpURLConnection? = null
        try {
            connection = (URL("$apiBaseUrl/bot$token/${kind.method}").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 30_000
                readTimeout = 120_000
                doOutput = true
                instanceFollowRedirects = false
                // Streams from disk; without a fixed length the whole video would be held in memory.
                setFixedLengthStreamingMode(prefix.size + file.length() + suffix.size)
                setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
            }
            connection.outputStream.use { output ->
                output.write(prefix)
                file.inputStream().use { it.copyTo(output, 64 * 1024) }
                output.write(suffix)
            }
            val status = connection.responseCode
            val body = (if (status in 200..299) connection.inputStream else connection.errorStream)
                ?.bufferedReader()?.use { it.readText().take(64 * 1024) }.orEmpty()
            val json = runCatching { Json.parseToJsonElement(body) as? JsonObject }.getOrNull()
            if (status in 200..299 && (json?.get("ok") as? JsonPrimitive)?.contentOrNull == "true") {
                ToolResult(true, "${kind.field} sent", verification = VerificationState.VERIFIED)
            } else {
                val reason = (json?.get("description") as? JsonPrimitive)?.contentOrNull?.take(200) ?: "HTTP $status"
                val hint = if (reason.contains("chat not found")) " The owner must open the bot in Telegram and press Start once." else ""
                ToolResult(false, payload = "Telegram refused the ${kind.field}: $reason.$hint", error = ToolError.NETWORK_ERROR, recoverable = status == 429 || status >= 500)
            }
        } catch (_: Exception) {
            // The exception text can contain the URL, and so the bot token.
            ToolResult(false, payload = "The upload to Telegram was interrupted.", error = ToolError.NETWORK_ERROR, recoverable = true)
        } finally { connection?.disconnect() }
    }

    private enum class Upload(val method: String, val field: String) {
        PHOTO("sendPhoto", "photo"), VIDEO("sendVideo", "video"), AUDIO("sendAudio", "audio"), DOCUMENT("sendDocument", "document");

        companion object {
            /** Telegram plays only MP3 and M4A as audio and MP4 as video; everything else travels as a file. */
            fun forMimeType(mimeType: String) = when (mimeType) {
                "image/jpeg", "image/png" -> PHOTO
                "video/mp4" -> VIDEO
                "audio/mp4", "audio/mpeg" -> AUDIO
                else -> DOCUMENT
            }
        }
    }

    private companion object {
        const val NO_CHAT = "Telegram owner chat id is not set. Ask the owner to save it in Dark Lord Settings."
        const val NO_TOKEN = "Telegram bot token is not saved. Ask the owner to save it in Dark Lord Settings."
        fun extension(mimeType: String) = when (mimeType) {
            "image/jpeg" -> "jpg"; "image/png" -> "png"; "video/mp4" -> "mp4"; "video/webm" -> "webm"
            "audio/mp4" -> "m4a"; "audio/mpeg" -> "mp3"; "audio/wav" -> "wav"; "application/pdf" -> "pdf"; "text/plain" -> "txt"
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet" -> "xlsx"
            else -> "bin"
        }
    }
}
