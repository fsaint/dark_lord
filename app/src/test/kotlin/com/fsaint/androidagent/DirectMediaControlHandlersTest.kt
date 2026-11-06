package com.fsaint.androidagent

import com.fsaint.androidagent.artifacts.ArtifactMetadata
import com.fsaint.androidagent.artifacts.ArtifactStore
import com.fsaint.androidagent.capabilities.camera.VideoClip
import com.fsaint.androidagent.model.ToolCall
import com.fsaint.androidagent.model.ToolResult
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest

class DirectMediaControlHandlersTest {
    @Test
    fun directVideoStopReturnsAnArtifactAndNoFilePath() = runTest {
        val dir = Files.createTempDirectory("direct-video").toFile()
        val clipFile = java.io.File(dir, "video-1.mp4").apply { writeBytes(ByteArray(64) { 7 }) }
        val store = ArtifactStore(java.io.File(dir, "artifacts"))
        val controls = DirectMediaControlHandlers(
            lease = MediaResourceCoordinator(),
            onStartVideo = { ToolResult(success = true, payload = Unit) },
            onStopVideo = { ToolResult(true, VideoClip(clipFile, "video/mp4", 1280, 720, 1_000)) },
            onStartMicrophone = { ToolResult(success = true, payload = Unit) },
            onStopMicrophone = { ToolResult<Any>(true) },
            onRecordMicrophone = { ToolResult(true) },
            storeVideo = { clip -> store.store(clip.file.readBytes(), clip.mimeType) },
        )
        val handlers = controls.handlers()
        handlers.getValue("camera.startVideo")(ToolCall("camera.startVideo"))

        val stopped = handlers.getValue("camera.stopVideo")(ToolCall("camera.stopVideo"))

        assertTrue(stopped.success)
        val artifact = stopped.payload as ArtifactMetadata
        assertEquals("video/mp4", artifact.mimeType)
        assertEquals(64L, artifact.sizeBytes)
        assertFalse(clipFile.exists(), "the raw clip file must be removed once stored")
        assertFalse(stopped.payload.toString().contains(dir.path), "no filesystem path may reach the model")
    }
}
