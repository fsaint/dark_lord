package com.fsaint.androidagent.runtime

import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class ReliableTelegramTest {
    private val token = object : TelegramBotTokenProvider {
        override suspend fun apiToken() = "123456789:ABCDEFGHIJKLMNOPQRSTUVWXYZabcd"
    }
    private val bodies = mutableListOf<String>()
    private fun client(status: Int, body: String) = TelegramBotClient(object : TelegramHttpTransport {
        override suspend fun execute(request: TelegramHttpRequest): TelegramHttpResponse {
            bodies += request.body
            return TelegramHttpResponse(status, body)
        }
    }, token)

    @Test
    fun longReplyIsDeliveredInOrderedPieces() = runTest {
        val text = (1..3_000).joinToString(" ") { "word$it" }

        TelegramReplySender(client(200, """{"ok":true,"result":{"message_id":1}}""")).send("TELEGRAM", "42", text)

        assertTrue(bodies.size > 1)
        val pieces = splitTelegramText(text)
        assertEquals(pieces.size, bodies.size)
        assertTrue(pieces.all { it.length in 1..4_096 })
        assertEquals(text.split(" "), pieces.flatMap { it.split(" ") })
    }

    @Test
    fun unbrokenTextIsSplitWithoutCuttingAnEmojiInHalf() {
        val text = "a" + "\uD83D\uDE00".repeat(5_000)

        val pieces = splitTelegramText(text)

        assertEquals(text, pieces.joinToString(""))
        assertTrue(pieces.none { it.last().isHighSurrogate() || it.first().isLowSurrogate() })
    }

    @Test
    fun pollingFailureIsReportedInsteadOfLookingLikeNoMessages() = runTest {
        val error = assertFailsWith<TelegramPollException> {
            client(409, """{"ok":false,"error_code":409,"description":"Conflict: terminated by other getUpdates request"}""").getUpdates(null, 0)
        }
        assertEquals(409, error.errorCode)
        assertTrue("Conflict" in error.message.orEmpty())
    }

    @Test
    fun eachPollAsksForABoundedBatchSoABacklogCannotExceedTheResponseLimit() = runTest {
        client(200, """{"ok":true,"result":[]}""").getUpdates(null, 0)
        assertTrue("\"limit\":10" in bodies.single())
    }
}
