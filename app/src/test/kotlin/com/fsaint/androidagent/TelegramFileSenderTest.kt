package com.fsaint.androidagent

import com.fsaint.androidagent.artifacts.ArtifactStore
import com.fsaint.androidagent.model.ToolCall
import com.fsaint.androidagent.model.ToolError
import com.fsaint.androidagent.runtime.TelegramBotTokenProvider
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import java.nio.file.Files
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class TelegramFileSenderTest {
    private val artifacts = ArtifactStore(Files.createTempDirectory("telegram-photo").toFile())
    private val token = object : TelegramBotTokenProvider { override suspend fun apiToken() = "123:abc" }
    private val missingToken = object : TelegramBotTokenProvider {
        override suspend fun apiToken(): String = throw IllegalStateException("no token")
    }

    @Test fun explainsMissingOwnerChatIdInsteadOfBarePermissionError() = runTest {
        artifacts.store(byteArrayOf(1), "image/jpeg")
        val send = TelegramFileSender(token, artifacts) { null }.handlers().getValue("telegram.send_photo")
        val result = send(ToolCall("telegram.send_photo"))
        assertEquals(ToolError.PERMISSION_REQUIRED, result.error)
        assertTrue(result.payload.toString().contains("chat id"), result.payload.toString())
    }

    @Test fun explainsMissingBotTokenInsteadOfBarePermissionError() = runTest {
        val photo = artifacts.store(byteArrayOf(1), "image/jpeg")
        val send = TelegramFileSender(missingToken, artifacts) { "42" }.handlers().getValue("telegram.send_photo")
        val result = send(ToolCall("telegram.send_photo", mapOf("artifactId" to photo.id)))
        assertEquals(ToolError.PERMISSION_REQUIRED, result.error)
        assertTrue(result.payload.toString().contains("bot token"), result.payload.toString())
    }

    @Test fun blankArtifactWithNoPhotoThisTurnIsNotFound() = runTest {
        artifacts.store(byteArrayOf(1), "image/jpeg")
        val send = TelegramFileSender(token, artifacts) { "42" }.handlers().getValue("telegram.send_photo")

        val result = send(ToolCall("telegram.send_photo"))

        assertEquals(ToolError.NOT_FOUND, result.error)
        assertEquals("Specify which photo to send by artifactId.", result.payload)
    }

    @Test fun videoIsStreamedToSendVideoAndOtherTypesUseTheirOwnMethod() = runTest {
        val bytes = ByteArray(300_000) { it.toByte() }
        val cases = mapOf("video/mp4" to "sendVideo", "audio/mp4" to "sendAudio", "image/jpeg" to "sendPhoto", "audio/wav" to "sendDocument")
        for ((mime, method) in cases) FakeTelegram(200, """{"ok":true}""").use { server ->
            val saved = artifacts.store(bytes, mime)
            val result = TelegramFileSender(token, artifacts, server.url) { "42" }.send(saved.id)

            assertTrue(result.success, "$mime ${result.payload}")
            val request = server.request()
            assertTrue(request.startsWith("POST /bot123:abc/$method "), request.take(80))
            assertTrue(request.contains("name=\"chat_id\"\r\n\r\n42\r\n"))
            assertTrue(request.contains(String(bytes, Charsets.ISO_8859_1)))
        }
    }

    @Test fun telegramRefusalIsExplainedAndNotRetriedAndNeverLeaksTheToken() = runTest {
        FakeTelegram(400, """{"ok":false,"description":"Bad Request: chat not found"}""").use { server ->
            val saved = artifacts.store(byteArrayOf(1), "video/mp4")
            val result = TelegramFileSender(token, artifacts, server.url) { "42" }.send(saved.id)

            assertEquals(false, result.recoverable)
            assertTrue(result.payload.toString().contains("press Start"), result.payload.toString())
            assertTrue(!result.payload.toString().contains("123:abc"))
        }
    }

    @Test fun photoToolRejectsAVideo() = runTest {
        val saved = artifacts.store(byteArrayOf(1), "video/mp4")
        val send = TelegramFileSender(token, artifacts) { "42" }.handlers().getValue("telegram.send_photo")
        assertEquals(ToolError.SCOPE_DENIED, send(ToolCall("telegram.send_photo", mapOf("artifactId" to saved.id))).error)
    }

    /** Answers one request, recording it byte for byte. */
    private class FakeTelegram(status: Int, body: String) : AutoCloseable {
        private val socket = java.net.ServerSocket(0, 1, java.net.InetAddress.getLoopbackAddress())
        private val received = java.util.concurrent.CompletableFuture<String>()
        val url = "http://127.0.0.1:${socket.localPort}"
        init {
            kotlin.concurrent.thread(isDaemon = true) {
                runCatching { socket.accept().use { client ->
                    val input = client.getInputStream()
                    val data = java.io.ByteArrayOutputStream()
                    while (!data.toString("ISO-8859-1").contains("\r\n\r\n")) data.write(input.read())
                    val length = Regex("(?i)content-length: (\\d+)").find(data.toString("ISO-8859-1"))!!.groupValues[1].toInt()
                    data.write(input.readNBytes(length))
                    received.complete(data.toString("ISO-8859-1"))
                    client.getOutputStream().write("HTTP/1.1 $status X\r\nContent-Length: ${body.length}\r\nConnection: close\r\n\r\n$body".toByteArray())
                } }.onFailure(received::completeExceptionally)
            }
        }
        fun request(): String = received.get(5, java.util.concurrent.TimeUnit.SECONDS)
        override fun close() = socket.close()
    }
}
