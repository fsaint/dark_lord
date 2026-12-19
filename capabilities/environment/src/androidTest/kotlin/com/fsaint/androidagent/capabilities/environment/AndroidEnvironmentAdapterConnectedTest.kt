package com.fsaint.androidagent.capabilities.environment

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import android.util.Log
import kotlin.math.sqrt
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidEnvironmentAdapterConnectedTest {
    @Test fun reportsEnvironmentStatusWithoutCrashing() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val result = EnvironmentCapability(AndroidEnvironmentAdapter(context)).status()
        assertTrue(result.details.containsKey("supported"))
        assertTrue(result.details.containsKey("locationPermission"))
    }

    @Test fun readsLiveValuesFromThePhonesSensors() = runBlocking {
        val environment = EnvironmentCapability(AndroidEnvironmentAdapter(InstrumentationRegistry.getInstrumentation().targetContext))
        for (sensor in listOf("gravity", "accelerometer", "gyroscope", "magnetometer", "compass", "light", "pressure", "hinge_angle", "proximity")) {
            val result = environment.readSensor(sensor, 500)
            Log.i("DarkLordSensors", "$sensor -> ${result.payload ?: result.error}")
            if (sensor != "proximity") assertTrue("$sensor ${result.payload} ${result.error}", result.success)
        }
        val gravity = environment.readSensor("gravity", 500).payload as SensorReading
        val strength = sqrt(gravity.values.values.sumOf { it.average * it.average })
        assertTrue("gravity was $strength", strength in 9.0..10.5)
    }
}
