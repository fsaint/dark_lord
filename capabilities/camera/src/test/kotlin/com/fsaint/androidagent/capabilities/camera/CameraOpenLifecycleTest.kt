package com.fsaint.androidagent.capabilities.camera

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CameraOpenLifecycleTest {
    private val closed = mutableListOf<String>()
    private var quits = 0
    private val lifecycle = CameraOpenLifecycle<String>(close = { closed += it }, quit = { quits++ })

    @Test
    fun lateOpenAfterTimeoutClosesCamera() {
        lifecycle.finish()
        assertEquals(0, quits, "thread must stay alive until the pending open resolves")

        assertFalse(lifecycle.opened("camera-0"))

        assertEquals(listOf("camera-0"), closed)
        assertEquals(1, quits)
    }

    @Test
    fun finishAfterOpenClosesOnceAndQuits() {
        assertTrue(lifecycle.opened("camera-0"))
        lifecycle.finish()

        assertEquals(listOf("camera-0"), closed)
        assertEquals(1, quits)
    }

    @Test
    fun failureAfterTimeoutQuitsWithoutClose() {
        lifecycle.finish()
        lifecycle.failed()

        assertTrue(closed.isEmpty())
        assertEquals(1, quits)
    }

    @Test
    fun uncollectedVideoIsDeletedOnNextStart() {
        val file = Files.createTempFile("clip", ".mp4").toFile()

        VideoClip(file, "video/mp4", 1280, 720, 15).discardUncollected()

        assertFalse(file.exists())
    }
}
