package com.fsaint.androidagent

import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings

object BackgroundRuntimeSettings {
    fun intent(contextPackageName: String, canRequestIgnoreBatteryOptimizations: Boolean): Intent {
        val packageUri = Uri.parse("package:$contextPackageName")
        return if (canRequestIgnoreBatteryOptimizations) {
            Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, packageUri)
        } else {
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, packageUri)
        }
    }

    fun intent(packageManager: PackageManager, packageName: String): Intent {
        val requestIntent = intent(packageName, canRequestIgnoreBatteryOptimizations = true)
        return if (requestIntent.resolveActivity(packageManager) != null) {
            requestIntent
        } else {
            intent(packageName, canRequestIgnoreBatteryOptimizations = false)
        }
    }

    fun notificationIntent(packageName: String): Intent =
        Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
            .putExtra(Settings.EXTRA_CHANNEL_ID, AgentRuntimeService.CHANNEL_ID)
}
