package com.fsaint.androidagent.data

import androidx.test.core.app.ApplicationProvider
import com.fsaint.androidagent.runtime.*
import com.fsaint.androidagent.model.*
import com.fsaint.androidagent.policy.*
import kotlinx.coroutines.*
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.*

@RunWith(RobolectricTestRunner::class)
class ChatTurnCoordinatorTest {
    @Test fun unrelatedVoiceTurnKeepsPhotoHistoricalAndPreservesCurrentQuestion() = runTest {
        val db = AgentDatabaseTestFactory.inMemory(ApplicationProvider.getApplicationContext())
        try {
            val store = ChatRepository(db)
            val chat = store.outside("owner")
            val seen = mutableListOf<ConversationRequest>()
            val turns = ChatTurnCoordinator(store, { ConversationImage("image/jpeg", byteArrayOf(9)) }, {}, {}, {
                seen += it
                ConversationResult("Done", ConversationTranscript(), 1, emptyList(), ConversationStopReason.FINAL_RESPONSE)
            })
            turns.run(request("photo", "Describe this photo", "CAPTURE"), chat.id, "saved-photo")
            assertNotNull(seen.last().image)
            assertTrue(seen.last().chatImages.isEmpty())
            turns.run(request("voice", "What is my battery level?"), chat.id)
            assertEquals("What is my battery level?", seen.last().userText)
            assertNull(seen.last().image)
            assertEquals(1, seen.last().chatImages.size)
            assertTrue(seen.last().chatImages.single().label.orEmpty().contains("Previously captured"))
            assertFalse(seen.last().chatImages.single().label.orEmpty().contains("default"))
            assertEquals(listOf("Describe this photo", "Done"), seen.last().priorMessages.map { it.text })
        } finally { db.close() }
    }
    @Test fun preparedCaptureIsAttachedBeforeAnalysisWithoutDuplicateUserInput() = runTest {
        val db = AgentDatabaseTestFactory.inMemory(ApplicationProvider.getApplicationContext())
        try {
            val store = ChatRepository(db)
            val chat = store.outside("owner")
            store.begin("owner", chat.id, "r1", "Look", "CAPTURE")
            store.attachPhoto("owner", "r1", "photo")
            val turns = ChatTurnCoordinator(store, { ConversationImage("image/jpeg", byteArrayOf(9)) }, {}, {}, {
                assertNotNull(it.image)
                assertTrue(it.chatImages.isEmpty())
                assertTrue(it.priorMessages.isEmpty())
                ConversationResult("A cup", ConversationTranscript(), 1, emptyList(), ConversationStopReason.FINAL_RESPONSE)
            })
            turns.run(request("r1", "Look"), chat.id, "photo", preparedPhoto = true)
            assertEquals(listOf("Look", "A cup"), store.messages("owner", chat.id).map { it.text })
        } finally { db.close() }
    }
    @Test fun unknownModelErrorIsShownInChat() = runTest {
        val db = AgentDatabaseTestFactory.inMemory(ApplicationProvider.getApplicationContext())
        try {
            val store = ChatRepository(db)
            val chat = store.outside("owner")
            val turns = ChatTurnCoordinator(store, { null }, {}, {}, {
                throw OpenAiProviderException(ToolError.NOT_FOUND, "model gpt-x unavailable")
            })
            assertFailsWith<OpenAiProviderException> { turns.run(request("m1", "hi"), chat.id) }
            assertEquals("The configured model is unavailable (model gpt-x unavailable). Change the model in Settings.",
                store.messages("owner", chat.id).last().text)
        } finally { db.close() }
    }
    @Test fun photoRequestCarriesAtMostThreeImagesWithinBudget() = runTest {
        val db = AgentDatabaseTestFactory.inMemory(ApplicationProvider.getApplicationContext())
        try {
            val store = ChatRepository(db)
            val chat = store.outside("owner")
            val seen = mutableListOf<ConversationRequest>()
            val big = ByteArray(900_000) { 1 }
            val turns = ChatTurnCoordinator(store, { ConversationImage("image/jpeg", big) }, {}, {}, {
                seen += it; ConversationResult("ok", ConversationTranscript(), 1, emptyList(), ConversationStopReason.FINAL_RESPONSE)
            })
            turns.run(request("p1", "first", "CAPTURE"), chat.id, "photo-1")
            turns.run(request("p2", "second", "CAPTURE"), chat.id, "photo-2")
            turns.run(request("p3", "third", "CAPTURE"), chat.id, "photo-3", selectedArtifactId = "photo-1")
            val last = seen.last()
            val images = listOfNotNull(last.image) + last.chatImages
            assertTrue(images.size <= ImageBudget.MAX_IMAGES)
            assertTrue(images.sumOf { it.bytes.size } <= ImageBudget.MAX_BYTES)
        } finally { db.close() }
    }

    @Test fun currentPhotoAlwaysFirst() = runTest {
        val db = AgentDatabaseTestFactory.inMemory(ApplicationProvider.getApplicationContext())
        try {
            val store = ChatRepository(db)
            val chat = store.outside("owner")
            val seen = mutableListOf<ConversationRequest>()
            val turns = ChatTurnCoordinator(store, { id -> ConversationImage("image/jpeg", ByteArray(1_000_000) { 1 }, id) }, {}, {}, {
                seen += it; ConversationResult("ok", ConversationTranscript(), 1, emptyList(), ConversationStopReason.FINAL_RESPONSE)
            })
            turns.run(request("p1", "first", "CAPTURE"), chat.id, "old-photo")
            turns.run(request("p2", "compare with the old one", "CAPTURE"), chat.id, "new-photo", selectedArtifactId = "old-photo")
            val last = seen.last()
            assertNotNull(last.image)
            assertTrue(last.image!!.label.orEmpty().contains("new-photo"))
            assertTrue(last.historyNotice.contains("old-photo"))
        } finally { db.close() }
    }

    @Test fun ownerTelegramMessageUsesTelegramChatHistory() = runTest {
        val db = AgentDatabaseTestFactory.inMemory(ApplicationProvider.getApplicationContext())
        try {
            val store = ChatRepository(db)
            val chat = store.channelChat("owner", "TELEGRAM")
            assertEquals(chat.id, store.channelChat("owner", "TELEGRAM").id)
            assertEquals("Telegram", chat.title)
            val seen = mutableListOf<ConversationRequest>()
            val turns = ChatTurnCoordinator(store, { null }, {}, {}, {
                seen += it; ConversationResult("Hello Felipe", ConversationTranscript(), 1, emptyList(), ConversationStopReason.FINAL_RESPONSE)
            })
            turns.run(request("tg1", "my name is Felipe", "TELEGRAM"), chat.id)
            val result = turns.run(request("tg2", "what is my name?", "TELEGRAM"), chat.id)
            assertEquals("Hello Felipe", result.response)
            assertEquals(listOf("my name is Felipe", "Hello Felipe"), seen.last().priorMessages.map { it.text })
        } finally { db.close() }
    }

    // Real time: Room I/O plus a suspended turn would let virtual time fire the 240 s turn timeout.
    @Test fun telegramTurnDoesNotSupersedeVoice() = runBlocking {
        val db = AgentDatabaseTestFactory.inMemory(ApplicationProvider.getApplicationContext())
        try {
            val store = ChatRepository(db)
            val outside = store.outside("owner")
            val telegram = store.channelChat("owner", "TELEGRAM")
            val releaseVoice = CompletableDeferred<Unit>()
            val turns = ChatTurnCoordinator(store, { null }, {}, {}, { req ->
                if (req.session.channel == "VOICE") releaseVoice.await()
                ConversationResult("answer ${req.userText}", ConversationTranscript(), 1, emptyList(), ConversationStopReason.FINAL_RESPONSE)
            })
            val voice = async(Dispatchers.Default) { turns.run(request("v1", "voice question", "VOICE"), outside.id) }
            withTimeout(5_000) { while (store.request("owner", "v1")?.state != "RUNNING") delay(10) }
            assertEquals("answer typed question", turns.run(request("tg3", "typed question", "TELEGRAM"), telegram.id).response)
            releaseVoice.complete(Unit)
            assertEquals("answer voice question", voice.await().response)
        } finally { db.close() }
    }

    private fun request(id: String, text: String, channel: String = "VOICE") = ConversationRequest(
        ScopeRegistry().sessionFor(Principal("owner", null, PrincipalRole.OWNER), channel),
        AgentEvent(id, "chat", "local", 0, emptyMap()), AgentContext(emptySet(), emptyMap()), text)

    @Test fun followupCarriesOriginalImageAndHistoryWithoutReusingToolBudget() = runTest {
        val db = AgentDatabaseTestFactory.inMemory(ApplicationProvider.getApplicationContext())
        try {
            val store = ChatRepository(db)
            val chat = store.outside("owner")
            val seen = mutableListOf<ConversationRequest>()
            val turns = ChatTurnCoordinator(store, { ConversationImage("image/jpeg", byteArrayOf(9)) }, {}, {}, { req ->
                seen += req
                ConversationResult("A red cup", ConversationTranscript(), 1, emptyList(), ConversationStopReason.FINAL_RESPONSE)
            })
            turns.run(request("r1", "Look"), chat.id, "photo")
            turns.run(request("r2", "What color?"), chat.id)
            assertContentEquals(byteArrayOf(9), seen.last().chatImages.single().bytes)
            assertEquals(listOf("Look", "A red cup"), seen.last().priorMessages.map { it.text })
            assertEquals(0, seen.last().transcript.nextTurn)
            val other = store.create("owner", "Other")
            turns.run(request("r3", "Hello", "LOCAL_API"), other.id)
            assertTrue(seen.last().priorMessages.isEmpty())
            assertTrue(seen.last().chatImages.isEmpty())
        } finally { db.close() }
    }
    @Test fun cancelledAnalysisKeepsCapturedPhotoAndDuplicateRequestDoesNotRunAgain() = runTest {
        val db = AgentDatabaseTestFactory.inMemory(ApplicationProvider.getApplicationContext())
        try {
            val store = ChatRepository(db)
            val chat = store.outside("owner")
            var calls = 0
            val turns = ChatTurnCoordinator(store, { ConversationImage("image/jpeg", byteArrayOf(9)) }, {}, {}, {
                calls++
                throw CancellationException("replaced")
            })
            assertFailsWith<CancellationException> { turns.run(request("r1", "Look"), chat.id, "photo") }
            assertEquals("INTERRUPTED", store.request("owner", "r1")!!.state)
            assertEquals("photo", store.messages("owner", chat.id).first().artifactId)
            turns.run(request("r1", "Look"), chat.id, "photo")
            assertEquals(1, calls)
        } finally { db.close() }
    }
}
