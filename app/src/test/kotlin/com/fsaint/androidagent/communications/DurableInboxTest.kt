package com.fsaint.androidagent.communications

import com.fsaint.androidagent.model.AgentEvent
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DurableInboxTest {
    private class Store : InboxStore {
        val rows = linkedMapOf<String, AgentEvent>()
        val done = mutableListOf<String>()
        override suspend fun enqueue(event: AgentEvent) { if (event.id !in done) rows.putIfAbsent(event.id, event) }
        override suspend fun pending(type: String) = rows.values.filter { it.type == type && it.id !in done }
        override suspend fun complete(eventId: String) { done += eventId }
    }

    private val store = Store()
    private val log = mutableListOf<String>()
    private var now = 1_000_000_000_000L
    private val keepAwake = object : KeepAwake {
        var held = 0
        override fun nudge() = Unit
        override suspend fun <T> during(block: suspend () -> T): T { held++; try { return block() } finally { held-- } }
    }
    private fun inbox(prepare: suspend () -> Unit = {}, dispatch: suspend (AgentEvent, String) -> Unit) =
        DurableInbox(store, keepAwake, dispatch, prepare, clock = { now }, log = { log += it })
    private fun sms(id: String, at: Long = now) = AgentEvent(id, "sms.received", "+1", at, mapOf("body" to id))

    @Test
    fun messageAcceptedWhileNothingIsRunningIsAnsweredLater() = runTest {
        val seen = mutableListOf<String>()
        inbox { _, _ -> error("never drained") }.accept(sms("a"))

        // A new process over the same store.
        inbox { event, channel -> seen += "$channel:${event.id}" }.drain("SMS")

        assertEquals(listOf("SMS:a"), seen)
        assertEquals(listOf("a"), store.done)
    }

    @Test
    fun messagesAreAnsweredInArrivalOrderAndOnce() = runTest {
        val seen = mutableListOf<String>()
        val inbox = inbox { event, _ -> seen += event.id }
        listOf("a", "b", "a", "c").forEach { inbox.accept(sms(it)) }
        val one = launch { inbox.drain("SMS") }
        val two = launch { inbox.drain("SMS") }
        one.join(); two.join()

        assertEquals(listOf("a", "b", "c"), seen)
    }

    @Test
    fun failedMessageDoesNotBlockTheNextAndIsRetriedAfterItsDelay() = runTest {
        val seen = mutableListOf<String>()
        var broken = true
        val inbox = inbox { event, _ -> seen += event.id; if (event.id == "a" && broken) error("send failed") }
        inbox.accept(sms("a")); inbox.accept(sms("b"))

        inbox.drain("SMS"); inbox.drain("SMS")
        assertEquals(listOf("a", "b"), seen)
        broken = false; now += 61_000
        inbox.drain("SMS")

        assertEquals(listOf("a", "b", "a"), seen)
        assertEquals(setOf("a", "b"), store.done.toSet())
    }

    @Test
    fun undeliverableReplyIsGivenUpInsteadOfRetriedForever() = runTest {
        var tries = 0
        val inbox = inbox { _, _ -> tries++; error("bad number") }
        inbox.accept(sms("a"))
        repeat(20) { inbox.drain("SMS"); now += 3_600_000 }
        assertEquals(8, tries)
        assertTrue(log.any { "gave up" in it })
    }

    @Test
    fun interruptedMessageStaysPendingAndReleasesTheWakeLock() = runTest {
        val started = CompletableDeferred<Unit>()
        val inbox = inbox { _, _ -> started.complete(Unit); kotlinx.coroutines.awaitCancellation() }
        inbox.accept(sms("a"))
        val job = launch { inbox.drain("SMS") }
        started.await()
        assertEquals(1, keepAwake.held)

        job.cancelAndJoin()

        assertEquals(0, keepAwake.held)
        assertEquals(listOf("a"), store.pending("sms.received").map { it.id })
        val seen = mutableListOf<String>()
        inbox { event, _ -> seen += event.id }.drain("SMS")
        assertEquals(listOf("a"), seen)
    }

    @Test
    fun interruptedMessageIsRetriedBySameInboxWithoutDelay() = runTest {
        var runs = 0
        val inbox = inbox { _, _ -> if (runs++ == 0) kotlinx.coroutines.awaitCancellation() }
        inbox.accept(sms("a"))
        val job = launch { inbox.drain("SMS") }
        runCurrent(); job.cancelAndJoin()
        inbox.drain("SMS")
        assertEquals(2, runs)
    }

    @Test
    fun slowTelegramTurnDoesNotHoldUpTexts() = runTest {
        val seen = mutableListOf<String>()
        val inbox = inbox { event, channel -> if (channel == "TELEGRAM") kotlinx.coroutines.awaitCancellation(); seen += event.id }
        inbox.accept(sms("t").copy(type = "telegram.received")); inbox.accept(sms("s"))
        val slow = launch { inbox.drain("TELEGRAM") }
        runCurrent()
        inbox.drain("SMS")
        assertEquals(listOf("s"), seen)
        slow.cancelAndJoin()
    }

    @Test
    fun veryOldMessagesAreClosedWithoutAReplyAndLogged() = runTest {
        val seen = mutableListOf<String>()
        val inbox = inbox { event, _ -> seen += event.id }
        inbox.accept(sms("old", now - 8 * 86_400_000L)); inbox.accept(sms("new"))
        inbox.drain("SMS")
        assertEquals(listOf("new"), seen)
        assertTrue("old" in store.done && log.any { "expired" in it })
    }

    @Test
    fun preparationRunsOnceBeforeTheFirstMessageIsStored() = runTest {
        var prepared = 0
        val inbox = inbox(prepare = { assertTrue(store.rows.isEmpty()); prepared++ }) { _, _ -> }
        inbox.accept(sms("a")); inbox.accept(sms("b")); inbox.drain("SMS")
        assertEquals(1, prepared)
    }
}
