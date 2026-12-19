package com.fsaint.androidagent.capabilities.environment

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.usb.UsbManager
import android.location.Location
import android.location.LocationManager
import android.nfc.NfcAdapter
import android.os.CancellationSignal
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.provider.ContactsContract
import java.io.File
import java.util.Collections
import kotlin.coroutines.resume
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

class AndroidEnvironmentAdapter(private val context: Context) : EnvironmentAdapter {
    override fun permissionGranted(permission: EnvironmentPermission) = context.checkSelfPermission(
        when (permission) {
            EnvironmentPermission.LOCATION -> Manifest.permission.ACCESS_COARSE_LOCATION
            EnvironmentPermission.CONTACTS -> Manifest.permission.READ_CONTACTS
            EnvironmentPermission.ACTIVITY -> Manifest.permission.ACTIVITY_RECOGNITION
        },
    ) == PackageManager.PERMISSION_GRANTED
    override fun supported() = true
    @Suppress("MissingPermission") // EnvironmentCapability checks the runtime permission before invoking this adapter.
    override fun locationStatus(): LocationStatus {
        val manager = context.getSystemService(LocationManager::class.java)
        val enabled = manager.isProviderEnabled(LocationManager.GPS_PROVIDER) || manager.isProviderEnabled(LocationManager.NETWORK_PROVIDER)
        val location = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER).asSequence()
            .mapNotNull { provider -> runCatching { manager.getLastKnownLocation(provider) }.getOrNull() }.firstOrNull()
        return LocationStatus(enabled, location?.latitude, location?.longitude)
    }
    @Suppress("MissingPermission") // EnvironmentCapability checks the runtime permission before invoking this adapter.
    override suspend fun currentLocation(): LocationFix? {
        val manager = context.getSystemService(LocationManager::class.java)
        val enabled = listOf(LocationManager.FUSED_PROVIDER, LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
            .filter { runCatching { manager.isProviderEnabled(it) }.getOrDefault(false) }
        val fresh = enabled.firstOrNull()?.let { provider ->
            withTimeoutOrNull(FIX_TIMEOUT_MS) {
                suspendCancellableCoroutine<Location?> { continuation ->
                    val cancel = CancellationSignal()
                    continuation.invokeOnCancellation { cancel.cancel() }
                    manager.getCurrentLocation(provider, cancel, Runnable::run) { continuation.resume(it) }
                }
            }
        }
        val location = fresh ?: enabled.mapNotNull { runCatching { manager.getLastKnownLocation(it) }.getOrNull() }
            .maxByOrNull { it.elapsedRealtimeNanos } ?: return null
        return LocationFix(
            latitude = location.latitude, longitude = location.longitude,
            accuracyMeters = location.accuracy.takeIf { location.hasAccuracy() },
            ageSeconds = (SystemClock.elapsedRealtimeNanos() - location.elapsedRealtimeNanos).coerceAtLeast(0) / 1_000_000_000,
            fresh = fresh != null,
            altitudeMeters = location.altitude.takeIf { location.hasAltitude() },
            speedMetersPerSecond = location.speed.takeIf { location.hasSpeed() },
            mapLink = "https://maps.google.com/?q=${location.latitude},${location.longitude}",
        )
    }

    override fun hasSensor(sensor: ReadableSensor) = findSensor(sensor) != null

    /** Step, hinge and proximity sensors may only exist in a wake-up version, which the default lookup can miss. */
    private fun findSensor(sensor: ReadableSensor): Sensor? = context.getSystemService(SensorManager::class.java).let { manager ->
        manager.getDefaultSensor(sensor.type) ?: manager.getSensorList(sensor.type).firstOrNull()
    }

    override suspend fun readSensor(sensor: ReadableSensor, durationMs: Long): SensorReading? {
        val manager = context.getSystemService(SensorManager::class.java)
        val hardware = findSensor(sensor) ?: return null
        val samples = Collections.synchronizedList(mutableListOf<List<Float>>())
        val first = CompletableDeferred<Unit>()
        val listener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                if (samples.size < MAX_SAMPLES) samples += if (sensor == ReadableSensor.COMPASS) heading(event.values) else event.values.toList()
                first.complete(Unit)
            }
            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
        }
        // Delivered off the main thread, so a busy screen cannot starve a short reading.
        val thread = HandlerThread("dark-lord-sensor").apply { start() }
        try {
            if (!manager.registerListener(listener, hardware, SAMPLE_PERIOD_US, Handler(thread.looper))) return null
            // Light, hinge and similar sensors report only on change, after one initial value.
            withTimeoutOrNull(FIRST_VALUE_TIMEOUT_MS) { first.await() } ?: return null
            delay(durationMs)
        } finally {
            manager.unregisterListener(listener)
            thread.quitSafely()
        }
        return summarize(sensor, synchronized(samples) { samples.toList() })
    }

    private fun heading(rotationVector: FloatArray): List<Float> {
        val matrix = FloatArray(9)
        SensorManager.getRotationMatrixFromVector(matrix, rotationVector.copyOf(minOf(rotationVector.size, 4)))
        val angles = SensorManager.getOrientation(matrix, FloatArray(3)).map { Math.toDegrees(it.toDouble()).toFloat() }
        return listOf((angles[0] + 360) % 360, angles[1], angles[2])
    }

    private companion object {
        const val FIX_TIMEOUT_MS = 30_000L
        const val FIRST_VALUE_TIMEOUT_MS = 3_000L
        const val SAMPLE_PERIOD_US = 50_000
        const val MAX_SAMPLES = 2_000
    }

    override fun sensors() = context.getSystemService(SensorManager::class.java).getSensorList(android.hardware.Sensor.TYPE_ALL)
        .take(100).map { SensorDescription(it.type.toString(), it.name.take(120)) }
    override fun nfcStatus(): NfcStatus {
        val nfc = NfcAdapter.getDefaultAdapter(context)
        return NfcStatus(nfc != null, nfc?.isEnabled == true)
    }
    override fun usbStatus(): UsbStatus {
        val usb = context.getSystemService(UsbManager::class.java)
        return UsbStatus(true, usb.deviceList.size.coerceAtMost(100))
    }
    override suspend fun contacts(): List<ContactSummary> {
        val result = mutableListOf<ContactSummary>()
        context.contentResolver.query(
            ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
            arrayOf(ContactsContract.CommonDataKinds.Phone.CONTACT_ID, ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME, ContactsContract.CommonDataKinds.Phone.NUMBER),
            null, null, "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} ASC",
        )?.use { cursor ->
            val id = cursor.getColumnIndexOrThrow(ContactsContract.CommonDataKinds.Phone.CONTACT_ID)
            val name = cursor.getColumnIndexOrThrow(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
            val phone = cursor.getColumnIndexOrThrow(ContactsContract.CommonDataKinds.Phone.NUMBER)
            while (cursor.moveToNext() && result.size < 100) result += ContactSummary(cursor.getString(id), cursor.getString(name).orEmpty().take(120), cursor.getString(phone)?.take(40))
        }
        return result
    }
    override suspend fun files(): List<FileSummary> = context.filesDir.listFiles().orEmpty().take(100).map { FileSummary(it.name.take(120), it.length().coerceAtMost(50L * 1024 * 1024), it.isDirectory) }
}
