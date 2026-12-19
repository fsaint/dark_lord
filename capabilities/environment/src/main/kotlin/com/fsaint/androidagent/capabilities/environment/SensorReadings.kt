package com.fsaint.androidagent.capabilities.environment

import android.hardware.Sensor
import kotlin.math.roundToInt

/** What a reading means, so the agent gets named numbers with units instead of a bare array. */
enum class ReadableSensor(val type: Int, val unit: String, val axes: List<String>) {
    ACCELEROMETER(Sensor.TYPE_ACCELEROMETER, "m/s²", XYZ),
    GYROSCOPE(Sensor.TYPE_GYROSCOPE, "rad/s", XYZ),
    MAGNETOMETER(Sensor.TYPE_MAGNETIC_FIELD, "µT", XYZ),
    GRAVITY(Sensor.TYPE_GRAVITY, "m/s²", XYZ),
    LINEAR_ACCELERATION(Sensor.TYPE_LINEAR_ACCELERATION, "m/s²", XYZ),
    /** Derived from the rotation vector: azimuth is the compass heading, 0 being magnetic north. */
    COMPASS(Sensor.TYPE_ROTATION_VECTOR, "degrees", listOf("azimuth", "pitch", "roll")),
    LIGHT(Sensor.TYPE_LIGHT, "lux", listOf("value")),
    PRESSURE(Sensor.TYPE_PRESSURE, "hPa", listOf("value")),
    PROXIMITY(Sensor.TYPE_PROXIMITY, "cm", listOf("value")),
    STEP_COUNTER(Sensor.TYPE_STEP_COUNTER, "steps since the phone last started", listOf("value")),
    HINGE_ANGLE(Sensor.TYPE_HINGE_ANGLE, "degrees, 0 closed and 180 flat", listOf("value")),
    AMBIENT_TEMPERATURE(Sensor.TYPE_AMBIENT_TEMPERATURE, "°C", listOf("value")),
    RELATIVE_HUMIDITY(Sensor.TYPE_RELATIVE_HUMIDITY, "%", listOf("value"));

    companion object {
        fun named(name: String?): ReadableSensor? = entries.firstOrNull { it.name.equals(name?.trim()?.replace(' ', '_'), ignoreCase = true) }
    }
}

private val XYZ = listOf("x", "y", "z")

data class AxisReading(val latest: Double, val average: Double, val min: Double, val max: Double)

data class SensorReading(val sensor: String, val unit: String, val samples: Int, val values: Map<String, AxisReading>, val note: String? = null)

/** Summarises raw samples; a compass average would be wrong across north, so it reports the latest heading only. */
internal fun summarize(sensor: ReadableSensor, samples: List<List<Float>>): SensorReading {
    val latest = samples.last()
    val values = sensor.axes.take(latest.size).mapIndexed { index, axis ->
        val column = samples.map { it[index].toDouble() }
        axis to if (sensor == ReadableSensor.COMPASS) {
            AxisReading(column.last().rounded(), column.last().rounded(), column.last().rounded(), column.last().rounded())
        } else {
            AxisReading(column.last().rounded(), column.average().rounded(), column.min().rounded(), column.max().rounded())
        }
    }.toMap()
    return SensorReading(sensor.name.lowercase(), sensor.unit, samples.size, values)
}

private fun Double.rounded() = (this * 1_000).let { if (kotlin.math.abs(it) < Int.MAX_VALUE) it.roundToInt() / 1_000.0 else this }
