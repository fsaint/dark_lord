package com.fsaint.androidagent.capabilities.environment

import com.fsaint.androidagent.model.AgentCapability
import com.fsaint.androidagent.model.AgentEvent
import com.fsaint.androidagent.model.AgentTool
import com.fsaint.androidagent.model.CapabilityStatus
import com.fsaint.androidagent.model.ToolCall
import com.fsaint.androidagent.model.ToolError
import com.fsaint.androidagent.model.ToolResult
import com.fsaint.androidagent.model.VerificationState
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow

data class EnvironmentTool(override val id: String) : AgentTool
data class LocationStatus(val enabled: Boolean, val latitude: Double?, val longitude: Double?)
data class LocationFix(
    val latitude: Double,
    val longitude: Double,
    val accuracyMeters: Float?,
    /** How old the position is; large when no fresh fix was possible and the last known one was used. */
    val ageSeconds: Long,
    val fresh: Boolean,
    val altitudeMeters: Double?,
    val speedMetersPerSecond: Float?,
    val mapLink: String,
)
data class SensorDescription(val type: String, val name: String)
data class NfcStatus(val supported: Boolean, val enabled: Boolean)
data class UsbStatus(val supported: Boolean, val deviceCount: Int)
data class ContactSummary(val id: String, val displayName: String, val phone: String?)
data class FileSummary(val name: String, val sizeBytes: Long, val directory: Boolean)

/** The runtime permission a read needs; most sensors, NFC, USB and app-private files need none. */
enum class EnvironmentPermission { LOCATION, CONTACTS, ACTIVITY }

interface EnvironmentAdapter {
    fun permissionGranted(permission: EnvironmentPermission): Boolean
    fun supported(): Boolean
    fun locationStatus(): LocationStatus
    /** A new position, or the last known one when none arrives in time; null when there is neither. */
    suspend fun currentLocation(): LocationFix?
    fun hasSensor(sensor: ReadableSensor): Boolean
    /** Samples for [durationMs] after the first value; null when the sensor stays silent. */
    suspend fun readSensor(sensor: ReadableSensor, durationMs: Long): SensorReading?
    fun sensors(): List<SensorDescription>
    fun nfcStatus(): NfcStatus
    fun usbStatus(): UsbStatus
    suspend fun contacts(): List<ContactSummary>
    suspend fun files(): List<FileSummary>
}

class EnvironmentCapability(private val adapter: EnvironmentAdapter) : AgentCapability {
    override val id = "environment"
    override val version = "1.0"
    override suspend fun initialize(): CapabilityStatus = status()
    override fun status() = CapabilityStatus(
        available = adapter.supported(),
        details = mapOf("supported" to adapter.supported().toString()) +
            EnvironmentPermission.entries.associate { it.name.lowercase() + "Permission" to adapter.permissionGranted(it).toString() },
    )
    override fun tools(): List<AgentTool> = TOOL_IDS.map(::EnvironmentTool)
    override fun events(): Flow<AgentEvent> = emptyFlow()

    fun locationStatus() = result(EnvironmentPermission.LOCATION) { adapter.locationStatus() }
    suspend fun currentLocation(): ToolResult<LocationFix> = try {
        denial(EnvironmentPermission.LOCATION) ?: adapter.currentLocation()
            ?.let { ToolResult(true, it, verification = VerificationState.VERIFIED) }
            ?: ToolResult(false, error = ToolError.TIMEOUT, recoverable = true)
    } catch (_: SecurityException) { ToolResult(false, error = ToolError.PERMISSION_REQUIRED, recoverable = true) }

    suspend fun readSensor(name: String?, durationMs: Long?): ToolResult<Any> {
        val sensor = ReadableSensor.named(name)
            ?: return ToolResult(false, "Unknown sensor. Choose one of: ${ReadableSensor.entries.joinToString { it.name.lowercase() }}.", error = ToolError.NOT_FOUND)
        denial<Any>(if (sensor == ReadableSensor.STEP_COUNTER) EnvironmentPermission.ACTIVITY else null)?.let { return it }
        if (!adapter.hasSensor(sensor)) return ToolResult(false, "This phone has no ${sensor.name.lowercase()} sensor.", error = ToolError.UNSUPPORTED)
        return try {
            adapter.readSensor(sensor, (durationMs ?: DEFAULT_SAMPLE_MS).coerceIn(100, MAX_SAMPLE_MS))
                ?.let { ToolResult(true, it, verification = VerificationState.VERIFIED) }
                ?: ToolResult(false, "The sensor reported nothing.", error = ToolError.TIMEOUT, recoverable = true)
        } catch (_: SecurityException) { ToolResult(false, error = ToolError.PERMISSION_REQUIRED, recoverable = true) }
    }

    fun sensors() = result(null) { adapter.sensors().take(MAX_ITEMS) }
    fun nfcStatus() = result(null) { adapter.nfcStatus() }
    fun usbStatus() = result(null) { adapter.usbStatus() }
    suspend fun contacts() = asyncResult(EnvironmentPermission.CONTACTS) { adapter.contacts().take(MAX_ITEMS) }
    suspend fun files() = asyncResult(null) { adapter.files().take(MAX_ITEMS) }

    fun toolHandlers(): Map<String, suspend (ToolCall) -> ToolResult<Any>> = mapOf(
        "location.status" to { locationStatus().any() },
        "location.current" to { currentLocation().any() },
        "sensors.list" to { sensors().any() },
        "sensors.read" to { call -> readSensor(call.arguments["sensor"], call.arguments["durationMs"]?.toLongOrNull()) },
        "nfc.status" to { nfcStatus().any() },
        "usb.status" to { usbStatus().any() },
        "contacts.list" to { contacts().any() },
        "files.list" to { files().any() },
    )

    private fun <T> result(permission: EnvironmentPermission?, read: () -> T): ToolResult<T> = denial(permission) ?: try {
        ToolResult(true, read(), verification = VerificationState.VERIFIED)
    } catch (_: SecurityException) { ToolResult(false, error = ToolError.PERMISSION_REQUIRED, recoverable = true) }

    internal fun <T> denial(permission: EnvironmentPermission?): ToolResult<T>? = when {
        !adapter.supported() -> ToolResult(false, error = ToolError.UNSUPPORTED)
        permission != null && !adapter.permissionGranted(permission) -> ToolResult(false, error = ToolError.PERMISSION_REQUIRED, recoverable = true)
        else -> null
    }

    private companion object { const val MAX_ITEMS = 100; const val DEFAULT_SAMPLE_MS = 1_000L; const val MAX_SAMPLE_MS = 30_000L; val TOOL_IDS = listOf("location.status", "location.current", "sensors.list", "sensors.read", "nfc.status", "usb.status", "contacts.list", "files.list") }
}

private suspend fun <T> EnvironmentCapability.asyncResult(permission: EnvironmentPermission?, read: suspend () -> T): ToolResult<T> = try {
    // Suspend adapters retain the same policy boundary as synchronous reads.
    denial(permission) ?: ToolResult(true, read(), verification = VerificationState.VERIFIED)
} catch (_: SecurityException) { ToolResult(false, error = ToolError.PERMISSION_REQUIRED, recoverable = true) }

private fun <T> ToolResult<T>.any() = ToolResult<Any>(success, payload as Any?, error, recoverable, verification)
