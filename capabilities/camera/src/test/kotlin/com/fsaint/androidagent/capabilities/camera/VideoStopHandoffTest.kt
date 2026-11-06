package com.fsaint.androidagent.capabilities.camera

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class VideoStopHandoffTest {
    private val discarded = mutableListOf<String>()
    private val videos = VideoStopHandoff<String, String> { discarded += it }

    @Test
    fun stopDuringLimitFinishWaitsForTheClip() = runBlocking {
        assertTrue(videos.tryStart()); videos.activate("rec"); videos.startFinished()
        val finishing = CompletableDeferred<Unit>()
        val release = java.util.concurrent.CountDownLatch(1)
        val limit = thread {
            videos.finishAtLimit { video -> finishing.complete(Unit); release.await(); "clip-of-$video" }
        }
        finishing.await()
        val stop = async(Dispatchers.Default) { videos.take() }
        Thread.sleep(50)
        release.countDown()
        limit.join()

        assertEquals(VideoStopHandoff.Taken.Collected("clip-of-rec"), withTimeout(2_000) { stop.await() })
    }

    @Test
    fun stopBeforeLimitTakesTheActiveRecording() = runBlocking {
        assertTrue(videos.tryStart()); videos.activate("rec"); videos.startFinished()
        assertEquals(VideoStopHandoff.Taken.Active("rec"), videos.take())
        videos.finishAtLimit { error("already stopped") }
        assertEquals(VideoStopHandoff.Taken.None, videos.take())
    }

    @Test
    fun newRecordingDiscardsAnUncollectedClipAndIsBusyWhileRecording() = runBlocking {
        assertTrue(videos.tryStart()); videos.activate("rec"); videos.startFinished()
        assertFalse(videos.tryStart())
        videos.finishAtLimit { "clip" }
        assertTrue(videos.tryStart())
        assertEquals(listOf("clip"), discarded)
    }
}
