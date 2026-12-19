package com.fsaint.androidagent

import com.fsaint.androidagent.artifacts.ArtifactStore
import com.fsaint.androidagent.capabilities.audio.AudioFileRecorder
import com.fsaint.androidagent.capabilities.camera.VideoClip
import com.fsaint.androidagent.model.ToolCall
import com.fsaint.androidagent.model.ToolError
import com.fsaint.androidagent.model.ToolResult
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.assertTrue
import kotlinx.coroutines.test.advanceTimeBy

class BackgroundJobManagerTest {
    @Test
    fun videoStartEntersRunningAndOwnsForegroundMediaService() = runTest {
        val foreground = FakeMediaForeground()
        val manager = manager(
            scope = backgroundScope,
            foreground = foreground,
            startVideo = { ToolResult(success = true, payload = Unit) },
        )

        val started = manager.start(ToolCall("jobs.start", mapOf("type" to "video", "durationMs" to "600000")))
        runCurrent()

        assertEquals(BackgroundJobStatus.RUNNING.name, startedStatus(manager, started))
        assertEquals(listOf(jobId(started)), foreground.started)
    }

    @Test
    fun stoppingVideoCompletesWithMp4Artifact() = runTest {
        val output = Files.createTempFile("video-job", ".mp4").toFile().apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val foreground = FakeMediaForeground()
        val manager = manager(
            scope = backgroundScope,
            foreground = foreground,
            startVideo = { ToolResult(success = true, payload = Unit) },
            stopVideo = { ToolResult(success = true, payload = VideoClip(output, "video/mp4", 1280, 720, 15)) },
        )
        val started = manager.start(ToolCall("jobs.start", mapOf("type" to "video", "durationMs" to "600000")))
        runCurrent()

        val stopped = manager.stop(jobId(started), null)

        val payload = stopped.payload as Map<*, *>
        assertEquals(BackgroundJobStatus.COMPLETED.name, payload["status"])
        assertEquals("video/mp4", (payload["artifact"] as Map<*, *>)["mimeType"])
        assertEquals(listOf(jobId(started)), foreground.stopped)
    }

    @Test
    fun cancellingVideoKeepsTheFinalizedMp4Artifact() = runTest {
        val output = Files.createTempFile("video-cancel", ".mp4").toFile().apply { writeBytes(byteArrayOf(4, 5, 6)) }
        val manager = manager(
            scope = backgroundScope,
            startVideo = { ToolResult(success = true, payload = Unit) },
            stopVideo = { ToolResult(success = true, payload = VideoClip(output, "video/mp4", 1280, 720, 15)) },
        )
        val started = manager.start(ToolCall("jobs.start", mapOf("type" to "video", "durationMs" to "600000")))
        runCurrent()

        val cancelled = manager.cancel(jobId(started))

        val payload = cancelled.payload as Map<*, *>
        assertEquals(BackgroundJobStatus.CANCELLED.name, payload["status"])
        assertEquals("video/mp4", (payload["artifact"] as Map<*, *>)["mimeType"])
    }

    @Test
    fun videoCameraStartWaitsForForegroundServiceAcknowledgement() = runTest {
        val acknowledgement = CompletableDeferred<Unit>()
        var startCalls = 0
        val manager = manager(
            scope = backgroundScope,
            foreground = object : MediaJobForeground {
                override suspend fun start(jobId: String, video: Boolean) = acknowledgement.await()
                override fun stop(jobId: String) = Unit
            },
            startVideo = { startCalls += 1; ToolResult(success = true, payload = Unit) },
        )

        manager.start(ToolCall("jobs.start", mapOf("type" to "video", "durationMs" to "600000")))
        runCurrent()
        assertEquals(0, startCalls)

        acknowledgement.complete(Unit)
        runCurrent()
        assertEquals(1, startCalls)
    }

    @Test
    fun activeVideoPreventsMicrophoneJobFromStarting() = runTest {
        val manager = manager(
            scope = backgroundScope,
            startVideo = { ToolResult(success = true, payload = Unit) },
        )

        manager.start(ToolCall("jobs.start", mapOf("type" to "video", "durationMs" to "600000")))
        val microphone = manager.start(ToolCall("jobs.start", mapOf("type" to "audio")))

        assertEquals(ToolError.DEVICE_BUSY, microphone.error)
    }

    @Test
    fun mediaJobRejectsStartWhileDirectMediaHandlerOwnsSharedLease() = runTest {
        val lease = MediaResourceCoordinator()
        val controls = DirectMediaControlHandlers(
            lease = lease,
            onStartVideo = { ToolResult(success = true, payload = Unit) },
            onStopVideo = { ToolResult(false, error = ToolError.APP_NOT_RUNNING) },
            onStartMicrophone = { ToolResult(success = true, payload = Unit) },
            onStopMicrophone = { ToolResult<Any>(false, error = ToolError.APP_NOT_RUNNING) },
            onRecordMicrophone = { ToolResult(false, error = ToolError.APP_NOT_RUNNING) },
            storeVideo = { it },
        )
        val manager = manager(scope = backgroundScope, lease = lease)

        val microphone = controls.handlers().getValue("microphone.start")(ToolCall("microphone.start"))
        val video = manager.start(ToolCall("jobs.start", mapOf("type" to "video")))

        assertEquals(true, microphone.success)
        assertEquals(ToolError.DEVICE_BUSY, video.error)
    }

    @Test
    fun idleDirectMediaStopDelegatesInsteadOfClaimingDeviceBusy() = runTest {
        var stopCalls = 0
        val controls = DirectMediaControlHandlers(
            lease = MediaResourceCoordinator(),
            onStartVideo = { ToolResult(success = true, payload = Unit) },
            onStopVideo = {
                stopCalls += 1
                ToolResult(false, error = ToolError.APP_NOT_RUNNING)
            },
            onStartMicrophone = { ToolResult(success = true, payload = Unit) },
            onStopMicrophone = { ToolResult<Any>(false, error = ToolError.APP_NOT_RUNNING) },
            onRecordMicrophone = { ToolResult(false, error = ToolError.APP_NOT_RUNNING) },
            storeVideo = { it },
        )

        val stopped = controls.handlers().getValue("camera.stopVideo")(ToolCall("camera.stopVideo"))

        assertEquals(1, stopCalls)
        assertEquals(ToolError.APP_NOT_RUNNING, stopped.error)
    }

    @Test
    fun recreatingAnActiveVideoMarksItInterruptedWithoutRestartingIt() = runTest {
        val store = MemoryJobStore()
        val foreground = FakeMediaForeground()
        val original = manager(
            scope = backgroundScope,
            foreground = foreground,
            store = store,
            startVideo = { ToolResult(success = true, payload = Unit) },
        )
        val started = original.start(ToolCall("jobs.start", mapOf("type" to "video", "durationMs" to "600000")))

        val recreated = manager(scope = backgroundScope, foreground = foreground, store = store)

        val payload = recreated.status(jobId(started)).payload as Map<*, *>
        assertEquals(BackgroundJobStatus.INTERRUPTED.name, payload["status"])
        assertEquals(emptyList(), foreground.started)
    }

    @Test
    fun cancelRunningAudioJobStopsMicrophone() = runTest {
        val mic = FakeAudioRecorder()
        val manager = manager(scope = backgroundScope, audio = mic)
        val started = manager.start(ToolCall("jobs.start", mapOf("type" to "audio", "durationMs" to "600000")))
        runCurrent()

        val cancelled = manager.cancel(jobId(started))

        assertEquals(BackgroundJobStatus.CANCELLED.name, (cancelled.payload as Map<*, *>)["status"])
        assertEquals(1, mic.stops)
    }

    @Test
    fun restoredPythonJobBecomesInterrupted() = runTest {
        val store = MemoryJobStore()
        store.save(BackgroundJob("job_py", "python", BackgroundJobStatus.RUNNING, 1, 1, mapOf("code" to "while True: pass")))

        val manager = manager(scope = backgroundScope, store = store)

        assertEquals(BackgroundJobStatus.INTERRUPTED.name, (manager.status("job_py").payload as Map<*, *>)["status"])
    }

    @Test
    fun stoppedAudioIsKeptAndSentToTheOwnerWithoutPolling() = runTest {
        val audio = FakeAudioRecorder()
        val delivery = FakeDelivery()
        val manager = manager(scope = backgroundScope, audio = audio, delivery = delivery)
        val started = manager.start(ToolCall("jobs.start", mapOf("type" to "audio", "sendWhenDone" to "true")))
        runCurrent()

        val stopped = manager.stop(null, "audio").payload as Map<*, *>
        runCurrent()

        assertEquals(BackgroundJobStatus.COMPLETED.name, stopped["status"])
        assertEquals("audio/mp4", (stopped["artifact"] as Map<*, *>)["mimeType"])
        assertEquals(listOf((stopped["artifact"] as Map<*, *>)["id"]), delivery.sent)
        assertEquals("Sent to Telegram", (manager.status(jobId(started)).payload as Map<*, *>)["delivery"])
    }

    @Test
    fun timedVideoIsSentWhenItFinishesAndRetriesAnInterruptedUpload() = runTest {
        val delivery = FakeDelivery(failures = 2)
        val clip = Files.createTempFile("clip", ".mp4").toFile().apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val manager = manager(scope = backgroundScope, delivery = delivery,
            startVideo = { ToolResult(true, Unit) }, stopVideo = { ToolResult(true, VideoClip(clip, "video/mp4", 1280, 720, 15_000)) })
        val started = manager.start(ToolCall("jobs.start", mapOf("type" to "video", "durationMs" to "15000", "sendWhenDone" to "true")))

        advanceTimeBy(14_999); runCurrent()
        assertEquals(0, delivery.sent.size)
        advanceTimeBy(60_000); runCurrent()

        assertEquals(3, delivery.sent.size)
        assertEquals("Sent to Telegram", (manager.status(jobId(started)).payload as Map<*, *>)["delivery"])
        assertEquals(emptyList(), delivery.told)
    }

    @Test
    fun recordingThatCannotBeSentSaysSoAtTheStart() = runTest {
        val delivery = FakeDelivery(problem = "Telegram bot token is not saved.")
        val manager = manager(scope = backgroundScope, delivery = delivery)

        val started = manager.start(ToolCall("jobs.start", mapOf("type" to "audio", "durationMs" to "1000", "sendWhenDone" to "true")))
        advanceTimeBy(2_000); runCurrent()

        assertTrue((started.payload as Map<*, *>)["delivery"].toString().contains("bot token"))
        assertEquals(emptyList(), delivery.sent)
    }

    @Test
    fun failedRecordingIsReportedInsteadOfGoingQuiet() = runTest {
        val delivery = FakeDelivery()
        val manager = manager(scope = backgroundScope, audio = FakeAudioRecorder(startError = ToolError.PERMISSION_REQUIRED), delivery = delivery)

        manager.start(ToolCall("jobs.start", mapOf("type" to "audio", "sendWhenDone" to "true")))
        runCurrent()

        assertEquals(1, delivery.told.size)
        assertTrue(delivery.told.single().contains("PERMISSION_REQUIRED"))
    }

    @Test
    fun cancelledRecordingIsNeitherSentNorReportedAsFailed() = runTest {
        val delivery = FakeDelivery()
        val manager = manager(scope = backgroundScope, delivery = delivery)
        val started = manager.start(ToolCall("jobs.start", mapOf("type" to "audio", "sendWhenDone" to "true")))
        runCurrent()

        manager.cancel(jobId(started)); runCurrent()

        assertEquals(emptyList(), delivery.sent)
        assertEquals(emptyList(), delivery.told)
    }

    private class FakeDelivery(private val problem: String? = null, private var failures: Int = 0) : RecordingDelivery {
        val sent = mutableListOf<String>()
        val told = mutableListOf<String>()
        override suspend fun problem() = problem
        override suspend fun send(artifactId: String): ToolResult<Any> {
            sent += artifactId
            return if (failures-- > 0) ToolResult(false, error = ToolError.NETWORK_ERROR, recoverable = true) else ToolResult(true, "sent")
        }
        override suspend fun tell(text: String) { told += text }
    }

    private class FakeAudioRecorder(private val startError: ToolError? = null) : AudioFileRecorder {
        var stops = 0
        private var recording = false
        override fun start(maxDurationMs: Long, maxBytes: Long): ToolError? { recording = startError == null; return startError }
        override fun stop(): java.io.File? {
            stops++
            if (!recording) return null
            recording = false
            return Files.createTempFile("audio", ".m4a").toFile().apply { writeBytes(byteArrayOf(1, 2, 3)) }
        }
    }

    private fun manager(
        scope: kotlinx.coroutines.CoroutineScope,
        foreground: MediaJobForeground = FakeMediaForeground(),
        store: MemoryJobStore = MemoryJobStore(),
        lease: MediaResourceLease = MediaResourceCoordinator(),
        startVideo: suspend (com.fsaint.androidagent.capabilities.camera.VideoStartRequest) -> ToolResult<Unit> = { ToolResult(false, error = ToolError.UNSUPPORTED) },
        stopVideo: suspend () -> ToolResult<VideoClip> = { ToolResult(false, error = ToolError.APP_NOT_RUNNING) },
        audio: AudioFileRecorder = FakeAudioRecorder(),
        delivery: RecordingDelivery? = null,
    ) = BackgroundJobManager(
        artifacts = ArtifactStore(Files.createTempDirectory("background-jobs").toFile()),
        audio = audio,
        delivery = delivery,
        scope = scope,
        startVideo = startVideo,
        stopVideo = stopVideo,
        stateStore = store,
        mediaForeground = foreground,
        mediaLease = lease,
    )

    private fun jobId(result: ToolResult<Any>): String = (result.payload as Map<*, *>)["jobId"] as String

    private fun startedStatus(manager: BackgroundJobManager, result: ToolResult<Any>): String =
        (manager.status(jobId(result)).payload as Map<*, *>)["status"] as String

    private class FakeMediaForeground : MediaJobForeground {
        val started = mutableListOf<String>()
        val stopped = mutableListOf<String>()
        override suspend fun start(jobId: String, video: Boolean) { started += jobId }
        override fun stop(jobId: String) { stopped += jobId }
    }

    private class MemoryJobStore : BackgroundJobStateStore {
        private val jobs = linkedMapOf<String, BackgroundJob>()
        override fun load(): List<BackgroundJob> = jobs.values.toList()
        override fun save(job: BackgroundJob) { jobs[job.id] = job }
    }
}
