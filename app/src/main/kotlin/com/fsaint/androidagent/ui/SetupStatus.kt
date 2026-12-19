package com.fsaint.androidagent.ui

import android.Manifest
import com.fsaint.androidagent.ModelConnection

/** The settings areas, each named for what it does for the owner. */
enum class SettingsPage(val title: String) {
    PEOPLE("You and others"),
    MODEL("AI model"),
    TEXTS("Text messages"),
    TELEGRAM("Telegram"),
    VOICE("Side button and voice"),
    SERVICES("Connected services"),
    ACCESS("Phone access"),
    BACKGROUND("Running in the background"),
    ADVANCED("Advanced"),
}

/** What the owner can let the agent use, in the words they would use to ask for it. */
enum class PhoneFeature(val title: String, val detail: String, vararg permissions: String) {
    CAMERA("Camera", "Take photos and video, use the flashlight", Manifest.permission.CAMERA),
    MICROPHONE("Microphone", "Record audio, sound in videos, voice requests", Manifest.permission.RECORD_AUDIO),
    LOCATION("Location", "Say where the phone is. Choose Precise.", Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION),
    STEPS("Physical activity", "Read the step counter", Manifest.permission.ACTIVITY_RECOGNITION),
    CONTACTS("Contacts", "Look up names and numbers", Manifest.permission.READ_CONTACTS),
    BLUETOOTH("Nearby devices", "See paired Bluetooth devices", Manifest.permission.BLUETOOTH_CONNECT),
    PHONE("Phone", "See call history and SIM details", Manifest.permission.READ_PHONE_STATE, Manifest.permission.READ_CALL_LOG, Manifest.permission.CALL_PHONE);

    val permissions: List<String> = permissions.toList()
}

val SMS_PERMISSIONS = listOf(Manifest.permission.READ_SMS, Manifest.permission.RECEIVE_SMS, Manifest.permission.SEND_SMS)

enum class Health { GOOD, ATTENTION, OFF }
data class PageStatus(val text: String, val health: Health)
data class SetupTask(val title: String, val reason: String, val page: SettingsPage)

/** What polling Telegram last showed. */
sealed interface TelegramLink {
    data object Unknown : TelegramLink
    data object Connected : TelegramLink
    data class Problem(val text: String) : TelegramLink
}

/** Everything the settings screens report, read from the phone rather than assumed. */
data class SetupState(
    val ownerNumber: String? = null,
    val ownerSet: Boolean = ownerNumber != null,
    val model: ModelConnection = ModelConnection(),
    val telegramTokenSaved: Boolean = false,
    val telegramOwnerId: String? = null,
    val telegramLink: TelegramLink = TelegramLink.Unknown,
    val granted: Set<String> = emptySet(),
    val defaultSmsApp: Boolean = false,
    val defaultAssistant: Boolean = false,
    val readsNotifications: Boolean = false,
    val controlsApps: Boolean = false,
    val notificationsAllowed: Boolean = false,
    val batteryUnrestricted: Boolean = false,
    val running: Boolean = false,
    val services: Int = 0,
    val servicesWorking: Int = 0,
) {
    val smsAllowed get() = granted.containsAll(SMS_PERMISSIONS)
    fun allows(feature: PhoneFeature) = granted.containsAll(feature.permissions)
    val missingFeatures get() = PhoneFeature.entries.filterNot(::allows)
    val canAnswer get() = ownerSet && model.savedKeys.isNotEmpty()

    /** What is left to do, most important first. */
    fun tasks(): List<SetupTask> = buildList {
        if (!ownerSet) add(SetupTask("Add your phone number", "Dark Lord only takes orders from you.", SettingsPage.PEOPLE))
        val other = model.savedKeys.firstOrNull { it != model.provider }
        if (model.provider !in model.savedKeys) add(SetupTask("Add your ${model.provider.label} key", if (other == null) "It can't answer anything without one." else "${other.label} answers until you do.", SettingsPage.MODEL))
        if (!smsAllowed) add(SetupTask("Let it answer texts", "Allow texts so it can read yours and reply.", SettingsPage.TEXTS))
        when {
            !telegramTokenSaved || telegramOwnerId == null -> add(SetupTask("Connect Telegram", "Photos, video and recordings arrive there.", SettingsPage.TELEGRAM))
            telegramLink is TelegramLink.Problem -> add(SetupTask("Fix Telegram", telegramLink.text, SettingsPage.TELEGRAM))
        }
        if (!defaultAssistant) add(SetupTask("Make it your assistant", "Needed for the side button and for recording while the phone is locked.", SettingsPage.VOICE))
        if (missingFeatures.isNotEmpty()) add(SetupTask("Allow more phone features", "Not allowed yet: ${missingFeatures.joinToString { it.title.lowercase() }}.", SettingsPage.ACCESS))
        if (!notificationsAllowed || !batteryUnrestricted) add(SetupTask("Keep it running", "Android may pause it and delay replies.", SettingsPage.BACKGROUND))
    }

    fun status(page: SettingsPage): PageStatus = when (page) {
        SettingsPage.PEOPLE -> if (ownerSet) PageStatus(ownerNumber ?: "Owner set", Health.GOOD) else PageStatus("Add your number", Health.ATTENTION)
        SettingsPage.MODEL -> {
            val backup = model.savedKeys.firstOrNull { it != model.provider }
            when {
                model.provider in model.savedKeys -> PageStatus(model.provider.label + (backup?.let { ", with ${it.label} as backup" } ?: ""), Health.GOOD)
                backup != null -> PageStatus("No ${model.provider.label} key. ${backup.label} answers.", Health.ATTENTION)
                else -> PageStatus("No key, so it can't answer", Health.ATTENTION)
            }
        }
        SettingsPage.TEXTS -> when {
            !ownerSet -> PageStatus("Add your number first", Health.OFF)
            !smsAllowed -> PageStatus("Not allowed yet", Health.ATTENTION)
            !running -> PageStatus("Stopped", Health.ATTENTION)
            else -> PageStatus("Ready for texts from you", Health.GOOD)
        }
        SettingsPage.TELEGRAM -> when {
            !telegramTokenSaved && telegramOwnerId == null -> PageStatus("Not set up", Health.OFF)
            !telegramTokenSaved -> PageStatus("Bot token missing", Health.ATTENTION)
            telegramOwnerId == null -> PageStatus("Your Telegram ID is missing", Health.ATTENTION)
            !running -> PageStatus("Stopped", Health.ATTENTION)
            telegramLink is TelegramLink.Problem -> PageStatus(telegramLink.text, Health.ATTENTION)
            telegramLink == TelegramLink.Connected -> PageStatus("Connected", Health.GOOD)
            else -> PageStatus("Connecting…", Health.OFF)
        }
        SettingsPage.VOICE -> when {
            !defaultAssistant -> PageStatus("Not your assistant yet", Health.ATTENTION)
            !allows(PhoneFeature.MICROPHONE) -> PageStatus("Microphone not allowed", Health.ATTENTION)
            else -> PageStatus("Hold the side button to talk", Health.GOOD)
        }
        SettingsPage.SERVICES -> when {
            services == 0 -> PageStatus("None yet", Health.OFF)
            servicesWorking == 0 -> PageStatus("$services saved", Health.OFF)
            else -> PageStatus("$servicesWorking of $services working", Health.GOOD)
        }
        SettingsPage.ACCESS -> if (missingFeatures.isEmpty()) PageStatus("Everything allowed", Health.GOOD)
            else PageStatus("${PhoneFeature.entries.size - missingFeatures.size} of ${PhoneFeature.entries.size} allowed", Health.ATTENTION)
        SettingsPage.BACKGROUND -> when {
            !notificationsAllowed -> PageStatus("Notifications are off, so it can't run", Health.ATTENTION)
            !running -> PageStatus("Stopped", Health.ATTENTION)
            !batteryUnrestricted -> PageStatus("Running, but Android may pause it", Health.ATTENTION)
            else -> PageStatus("Running", Health.GOOD)
        }
        SettingsPage.ADVANCED -> PageStatus("Diagnostics and testing", Health.OFF)
    }
}

/** Telegram's error codes in terms of what to do about them. */
fun telegramProblem(errorCode: Int?): String = when (errorCode) {
    401, 404 -> "Telegram doesn't accept this bot token"
    409 -> "This bot is being used somewhere else"
    else -> "Can't reach Telegram right now"
}
