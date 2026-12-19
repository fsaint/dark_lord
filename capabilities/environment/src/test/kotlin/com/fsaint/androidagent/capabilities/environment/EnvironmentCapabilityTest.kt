package com.fsaint.androidagent.capabilities.environment

import com.fsaint.androidagent.model.ToolError
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class EnvironmentCapabilityTest {
    @Test fun statusToolsReturnBoundedRecords() = runTest {
        val adapter = FakeEnvironmentAdapter(
            location = LocationStatus(true, 37.0, -122.0), sensors = listOf(SensorDescription("accelerometer", "Accelerometer")),
            nfc = NfcStatus(true, true), usb = UsbStatus(true, 1), contacts = listOf(ContactSummary("1", "Ada", "555")),
            files = listOf(FileSummary("notes.txt", 4, false)),
        )
        val capability = EnvironmentCapability(adapter)
        assertEquals(LocationStatus(true, 37.0, -122.0), capability.locationStatus().payload)
        assertEquals(1, capability.sensors().payload?.size)
        assertEquals(NfcStatus(true, true), capability.nfcStatus().payload)
        assertEquals(UsbStatus(true, 1), capability.usbStatus().payload)
        assertEquals(1, capability.contacts().payload?.size)
        assertEquals(1, capability.files().payload?.size)
    }

    @Test fun permissionAndUnsupportedStatesAreTruthful() = runTest {
        val capability = EnvironmentCapability(FakeEnvironmentAdapter(granted = emptySet(), supported = false))
        listOf(capability.locationStatus(), capability.sensors(), capability.nfcStatus(), capability.usbStatus(), capability.contacts(), capability.files())
            .forEach { result ->
                assertFalse(result.success)
                assertTrue(result.error == ToolError.PERMISSION_REQUIRED || result.error == ToolError.UNSUPPORTED)
            }
    }

    @Test fun permissionFreeReadsWorkWithoutLocationOrContacts() = runTest {
        val capability = EnvironmentCapability(FakeEnvironmentAdapter(granted = emptySet(), sensors = listOf(SensorDescription("1", "Accelerometer")), nfc = NfcStatus(true, false), usb = UsbStatus(true, 0)))
        assertTrue(capability.sensors().success)
        assertTrue(capability.nfcStatus().success)
        assertTrue(capability.usbStatus().success)
        assertTrue(capability.files().success)
        assertEquals(ToolError.PERMISSION_REQUIRED, capability.locationStatus().error)
        assertEquals(ToolError.PERMISSION_REQUIRED, capability.contacts().error)
    }

    @Test fun eachPermissionGatesOnlyItsOwnTool() = runTest {
        val locationOnly = EnvironmentCapability(FakeEnvironmentAdapter(granted = setOf(EnvironmentPermission.LOCATION)))
        assertTrue(locationOnly.locationStatus().success)
        assertEquals(ToolError.PERMISSION_REQUIRED, locationOnly.contacts().error)
        val contactsOnly = EnvironmentCapability(FakeEnvironmentAdapter(granted = setOf(EnvironmentPermission.CONTACTS)))
        assertTrue(contactsOnly.contacts().success)
        assertEquals(ToolError.PERMISSION_REQUIRED, contactsOnly.locationStatus().error)
    }

    @Test fun handlersExposeAllEnvironmentTools() = runTest {
        val keys = EnvironmentCapability(FakeEnvironmentAdapter()).toolHandlers().keys
        assertEquals(setOf("location.status", "location.current", "sensors.list", "sensors.read", "nfc.status", "usb.status", "contacts.list", "files.list"), keys)
    }

    @Test fun sensorReadingsCarryNamesUnitsAndARange() = runTest {
        val reading = summarize(ReadableSensor.ACCELEROMETER, listOf(listOf(0f, 2f, 9f), listOf(1f, 4f, 10f)))
        assertEquals(AxisReading(latest = 1.0, average = 0.5, min = 0.0, max = 1.0), reading.values["x"])
        assertEquals("m/s²", reading.unit)
        assertEquals(2, reading.samples)
    }

    @Test fun sensorReadsExplainUnknownMissingAndUnpermittedSensors() = runTest {
        val capability = EnvironmentCapability(FakeEnvironmentAdapter(granted = emptySet(), present = setOf(ReadableSensor.LIGHT, ReadableSensor.STEP_COUNTER)))
        assertTrue(capability.readSensor("light", null).success)
        assertTrue(capability.readSensor("heartbeat", null).payload.toString().contains("hinge_angle"))
        assertEquals(ToolError.UNSUPPORTED, capability.readSensor("relative_humidity", null).error)
        assertEquals(ToolError.PERMISSION_REQUIRED, capability.readSensor("step_counter", null).error)
    }

    @Test fun currentLocationNeedsPermissionAndReportsWhenNoPositionArrives() = runTest {
        assertEquals(ToolError.PERMISSION_REQUIRED, EnvironmentCapability(FakeEnvironmentAdapter(granted = emptySet())).currentLocation().error)
        assertEquals(ToolError.TIMEOUT, EnvironmentCapability(FakeEnvironmentAdapter()).currentLocation().error)
    }
}

private class FakeEnvironmentAdapter(
    private val granted: Set<EnvironmentPermission> = EnvironmentPermission.entries.toSet(),
    private val supported: Boolean = true,
    private val location: LocationStatus = LocationStatus(false, null, null),
    private val sensors: List<SensorDescription> = emptyList(),
    private val nfc: NfcStatus = NfcStatus(false, false),
    private val usb: UsbStatus = UsbStatus(false, 0),
    private val contacts: List<ContactSummary> = emptyList(),
    private val files: List<FileSummary> = emptyList(),
    private val present: Set<ReadableSensor> = emptySet(),
) : EnvironmentAdapter {
    override fun permissionGranted(permission: EnvironmentPermission) = permission in granted
    override fun supported() = supported
    override fun locationStatus() = location
    override fun sensors() = sensors
    override suspend fun currentLocation(): LocationFix? = null
    override fun hasSensor(sensor: ReadableSensor) = sensor in present
    override suspend fun readSensor(sensor: ReadableSensor, durationMs: Long) = summarize(sensor, listOf(listOf(1f)))
    override fun nfcStatus() = nfc
    override fun usbStatus() = usb
    override suspend fun contacts() = contacts
    override suspend fun files() = files
}
