package com.fsaint.androidagent

import android.content.Context
import android.os.BatteryManager
import com.fsaint.androidagent.model.ToolCall
import com.fsaint.androidagent.model.ToolResult
import com.fsaint.androidagent.model.VerificationState

/** `device.battery`: the phone's charge level as a percentage. */
class BatteryTool(private val context: Context) {
    val id = "device.tools"

    fun handlers(): Map<String, suspend (ToolCall) -> ToolResult<Any>> = mapOf(
        "device.battery" to { _ ->
            ToolResult(true, context.getSystemService(BatteryManager::class.java).getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY), verification = VerificationState.VERIFIED)
        },
    )
}
