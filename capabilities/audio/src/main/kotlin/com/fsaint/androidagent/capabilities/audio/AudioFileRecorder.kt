package com.fsaint.androidagent.capabilities.audio

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.MediaRecorder
import com.fsaint.androidagent.model.ToolError
import java.io.File

/** Records long audio straight to a compressed file, so length is not limited by memory. */
interface AudioFileRecorder {
    /** Returns why recording could not start, or null once the microphone is recording. */
    fun start(maxDurationMs: Long, maxBytes: Long): ToolError?

    /** Ends the recording and returns its M4A file, which the caller now owns; null if nothing was captured. */
    fun stop(): File?
}

class AndroidAudioFileRecorder(context: Context) : AudioFileRecorder {
    private val context = context.applicationContext
    private var active: Pair<MediaRecorder, File>? = null

    @Synchronized
    override fun start(maxDurationMs: Long, maxBytes: Long): ToolError? {
        if (active != null) return ToolError.DEVICE_BUSY
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return ToolError.PERMISSION_REQUIRED
        if (!context.packageManager.hasSystemFeature(PackageManager.FEATURE_MICROPHONE)) return ToolError.UNSUPPORTED
        val directory = File(context.filesDir, "audio-recordings").apply { mkdirs() }
        // Only one recording runs at a time, so anything still here was left by a killed process.
        directory.listFiles()?.forEach { it.delete() }
        val file = File.createTempFile("audio-", ".m4a", directory)
        val recorder = MediaRecorder(context)
        return try {
            recorder.setAudioSource(MediaRecorder.AudioSource.MIC)
            recorder.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            recorder.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            recorder.setAudioChannels(1)
            recorder.setAudioSamplingRate(44_100)
            recorder.setAudioEncodingBitRate(BIT_RATE)
            recorder.setMaxDuration(maxDurationMs.coerceIn(1, Int.MAX_VALUE.toLong()).toInt())
            recorder.setMaxFileSize(maxBytes)
            recorder.setOutputFile(file.absolutePath)
            recorder.prepare()
            recorder.start()
            active = recorder to file
            null
        } catch (error: Exception) {
            recorder.release()
            file.delete()
            if (error is SecurityException) ToolError.OS_RESTRICTED else ToolError.DEVICE_BUSY
        }
    }

    @Synchronized
    override fun stop(): File? {
        val (recorder, file) = active ?: return null
        active = null
        // Throws when the recorder already ended at its own limit (the file is complete) or captured nothing.
        runCatching { recorder.stop() }
        recorder.release()
        return file.takeIf { it.length() > 0 } ?: run { file.delete(); null }
    }

    private companion object { const val BIT_RATE = 64_000 }
}
