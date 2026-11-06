package com.fsaint.androidagent.capabilities.audio

import kotlinx.coroutines.runBlocking
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MicrophoneSessionTest {
    private class FakeRecorder(private val readDelayAfterStopMs: Long = 0) : RecorderPort {
        val stopped = CountDownLatch(1)
        @Volatile var released = false
        @Volatile var readActive = false
        @Volatile var releasedDuringRead = false
        override val initialized = true
        override val recording get() = stopped.count > 0
        override fun startRecording() = Unit
        override fun read(buffer: ShortArray): Int {
            readActive = true
            try {
                if (stopped.count == 0L) { if (readDelayAfterStopMs > 0) Thread.sleep(readDelayAfterStopMs); return -1 }
                buffer.fill(1000)
                return buffer.size
            } finally { readActive = false }
        }
        override fun stop() = stopped.countDown()
        override fun release() { releasedDuringRead = releasedDuringRead || readActive; released = true }
    }

    @Test
    fun micStopsItselfAtMaxBytesAndAllowsRestart() = runBlocking {
        val recorders = mutableListOf<FakeRecorder>()
        val adapter = AndroidMicrophoneAdapter(permissionGranted = { true }, hasMicrophone = { true }) { FakeRecorder().also { recorders += it } }

        assertEquals(MicrophoneOperationOutcome.Success, adapter.start(MicrophoneStartRequest(sampleRateHz = 16_000, maxBytes = 4_096)))
        assertTrue(recorders.single().stopped.await(2, TimeUnit.SECONDS), "recorder must stop at its byte limit")
        assertFalse(adapter.recording())

        assertEquals(MicrophoneOperationOutcome.Success, adapter.start(MicrophoneStartRequest(sampleRateHz = 16_000, maxBytes = 4_096)))
        assertTrue(recorders.first().released)
    }

    @Test
    fun releaseWaitsForCaptureThread() = runBlocking {
        val recorder = FakeRecorder(readDelayAfterStopMs = 2_500)
        val adapter = AndroidMicrophoneAdapter(permissionGranted = { true }, hasMicrophone = { true }) { recorder }
        adapter.start(MicrophoneStartRequest(sampleRateHz = 16_000, maxBytes = 1_000_000_000))
        Thread.sleep(50)

        adapter.stop()

        assertTrue(recorder.released)
        assertFalse(recorder.releasedDuringRead)
    }
}
