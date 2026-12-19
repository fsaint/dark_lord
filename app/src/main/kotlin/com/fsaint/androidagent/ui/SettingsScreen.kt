package com.fsaint.androidagent.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.fsaint.androidagent.ModelConnection
import com.fsaint.androidagent.ModelProvider

/** What is left to do, then how each part is doing. */
@Composable
fun SettingsScreen(state: SetupState, onOpen: (SettingsPage) -> Unit, onBack: () -> Unit) = SettingsPageScaffold("Settings", onBack) {
    val tasks = state.tasks()
    if (tasks.isEmpty()) {
        Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.primaryContainer, modifier = Modifier.fillMaxWidth()) {
            Text("Everything is set up. Text, message or talk to Dark Lord.", Modifier.padding(16.dp))
        }
    } else {
        Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.secondaryContainer, modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(if (tasks.size == 1) "One thing left" else "Next: ${tasks.size} things to finish", style = MaterialTheme.typography.labelLarge)
                // One step at a time, in the order that matters.
                Text(tasks.first().title, style = MaterialTheme.typography.titleLarge)
                Text(tasks.first().reason, style = MaterialTheme.typography.bodyMedium)
                Button(onClick = { onOpen(tasks.first().page) }) { Text("Continue") }
                if (tasks.size > 1) Text("Then: " + tasks.drop(1).joinToString(", ") { it.title.replaceFirstChar(Char::lowercase) } + ".", style = MaterialTheme.typography.bodySmall)
            }
        }
    }
    @Composable
    fun rows(vararg pages: SettingsPage) = RowGroup { pages.forEach { page -> PageRow(page.title, state.status(page)) { onOpen(page) } } }
    SectionTitle("Ways to reach it")
    rows(SettingsPage.TEXTS, SettingsPage.TELEGRAM, SettingsPage.VOICE)
    SectionTitle("What it can use")
    rows(SettingsPage.MODEL, SettingsPage.ACCESS, SettingsPage.SERVICES)
    SectionTitle("General")
    rows(SettingsPage.PEOPLE, SettingsPage.BACKGROUND, SettingsPage.ADVANCED)
}

@Composable
fun ModelSettingsPage(
    connection: ModelConnection,
    onChoose: (ModelProvider) -> Unit,
    onSaveKey: (ModelProvider, String) -> Unit,
    onSaveModel: (ModelProvider, String) -> Unit,
    onBack: () -> Unit,
) {
    val provider = connection.provider
    val other = ModelProvider.entries.first { it != provider }
    val currentModel = connection.models[provider] ?: provider.defaultModel
    // Keyed by provider so a half-typed key can never be saved to the other one.
    var apiKey by remember(provider) { mutableStateOf("") }
    var model by remember(provider, currentModel) { mutableStateOf(currentModel) }
    SettingsPageScaffold(SettingsPage.MODEL.title, onBack) {
        Explanation("This is what thinks and answers. Use your own key from OpenAI or Anthropic.")
        RowGroup {
            ModelProvider.entries.forEach { option ->
                ListItem(
                    headlineContent = { Text(option.label) },
                    supportingContent = { Text(if (option in connection.savedKeys) "Key saved" else "No key") },
                    leadingContent = { RadioButton(selected = option == provider, onClick = null) },
                    colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                    modifier = Modifier.selectable(selected = option == provider, role = Role.RadioButton) { onChoose(option) },
                )
            }
        }
        Explanation(
            if (other in connection.savedKeys) "If ${provider.label} can't answer, ${other.label} does."
            else "Save a ${other.label} key too and it answers whenever ${provider.label} can't.",
        )
        SectionTitle("${provider.label} key")
        OutlinedTextField(
            apiKey, { apiKey = it }, label = { Text(if (provider in connection.savedKeys) "Replace the saved key" else "Paste your key") }, placeholder = { Text(provider.keyHint) },
            supportingText = { Text("Encrypted on this phone and never shown again.") },
            visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            modifier = Modifier.fillMaxWidth(), singleLine = true,
        )
        Button(onClick = { onSaveKey(provider, apiKey); apiKey = "" }, enabled = apiKey.isNotBlank()) { Text("Save key") }
        SectionTitle("${provider.label} model")
        OutlinedTextField(
            model, { model = it }, label = { Text("Model ID") }, supportingText = { Text("Standard: ${provider.defaultModel}") },
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false), modifier = Modifier.fillMaxWidth(), singleLine = true,
        )
        Button(onClick = { onSaveModel(provider, model) }, enabled = model.isNotBlank() && model.trim() != currentModel) { Text("Save model") }
    }
}

@Composable
fun TextsSettingsPage(state: SetupState, onAllowSms: () -> Unit, onBecomeSmsApp: () -> Unit, onOpenPeople: () -> Unit, onBack: () -> Unit) = SettingsPageScaffold(SettingsPage.TEXTS.title, onBack) {
    StatusLine(state.status(SettingsPage.TEXTS))
    Explanation("Text this phone from your own number and Dark Lord texts back. Texts can't carry photos or recordings, so those arrive on Telegram.")
    RowGroup {
        AccessRow("Your number", state.ownerNumber ?: "The only number it takes orders from", state.ownerSet, "Add", onOpenPeople)
        AccessRow("Read and send texts", "Receive your message and reply", state.smsAllowed, onAllow = onAllowSms)
        AccessRow("Messaging app", "Optional. It answers your texts either way.", state.defaultSmsApp, "Set", onBecomeSmsApp)
    }
}

@Composable
fun TelegramSettingsPage(state: SetupState, onSaveToken: (String) -> Unit, onSaveOwnerId: (String) -> Unit, onBack: () -> Unit) {
    var token by remember { mutableStateOf("") }
    var ownerId by remember(state.telegramOwnerId) { mutableStateOf(state.telegramOwnerId.orEmpty()) }
    SettingsPageScaffold(SettingsPage.TELEGRAM.title, onBack) {
        StatusLine(state.status(SettingsPage.TELEGRAM))
        Explanation("Chat with Dark Lord from anywhere and receive the photos, videos and recordings it makes.")
        SectionTitle("1. Create your bot")
        Explanation("In Telegram, message @BotFather and send /newbot. It gives you a token to paste here.")
        OutlinedTextField(
            token, { token = it }, label = { Text(if (state.telegramTokenSaved) "Replace the saved token" else "Bot token") }, placeholder = { Text("123456:…") },
            visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            modifier = Modifier.fillMaxWidth(), singleLine = true,
        )
        Button(onClick = { onSaveToken(token); token = "" }, enabled = token.isNotBlank()) { Text("Save token") }
        SectionTitle("2. Tell it who you are")
        Explanation("Message @userinfobot and it replies with your numeric ID. Dark Lord takes orders only from that account.")
        OutlinedTextField(
            ownerId, { ownerId = it }, label = { Text("Your Telegram ID") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            modifier = Modifier.fillMaxWidth(), singleLine = true,
        )
        Button(onClick = { onSaveOwnerId(ownerId) }, enabled = ownerId.isNotBlank() && ownerId.trim() != state.telegramOwnerId) { Text("Save ID") }
        SectionTitle("3. Say hello")
        Explanation("Open your bot in Telegram and press Start. Until you do, it isn't allowed to message you.")
    }
}

@Composable
fun VoiceSettingsPage(state: SetupState, onBecomeAssistant: () -> Unit, onAllow: (PhoneFeature) -> Unit, onBack: () -> Unit) = SettingsPageScaffold(SettingsPage.VOICE.title, onBack) {
    StatusLine(state.status(SettingsPage.VOICE))
    Explanation("Hold the side button and speak. Being the assistant app also lets Dark Lord use the camera, microphone and location when you text it and the phone is locked.")
    RowGroup {
        AccessRow("Assistant app", "Opens when you hold the side button", state.defaultAssistant, "Set", onBecomeAssistant)
        AccessRow(PhoneFeature.MICROPHONE.title, "Hear what you say", state.allows(PhoneFeature.MICROPHONE)) { onAllow(PhoneFeature.MICROPHONE) }
    }
}

@Composable
fun AccessSettingsPage(
    state: SetupState,
    onAllow: (List<PhoneFeature>) -> Unit,
    onOpenNotificationAccess: () -> Unit,
    onOpenAccessibility: () -> Unit,
    onBack: () -> Unit,
) = SettingsPageScaffold(SettingsPage.ACCESS.title, onBack) {
    Explanation("Dark Lord can only use what you allow here. Only you can ask it to.")
    if (state.missingFeatures.size > 1) Button(onClick = { onAllow(state.missingFeatures) }) { Text("Allow all ${state.missingFeatures.size} missing") }
    RowGroup { PhoneFeature.entries.forEach { feature -> AccessRow(feature.title, feature.detail, state.allows(feature)) { onAllow(listOf(feature)) } } }
    SectionTitle("Extra control")
    Explanation("Optional. Android asks for these on its own settings pages.")
    RowGroup {
        AccessRow("Read notifications", "See what other apps notify you about", state.readsNotifications, "Open", onOpenNotificationAccess)
        AccessRow("Operate other apps", "Tap and type on screen for you", state.controlsApps, "Open", onOpenAccessibility)
    }
}

@Composable
fun BackgroundSettingsPage(state: SetupState, onStart: () -> Unit, onOpenBattery: () -> Unit, onOpenNotifications: () -> Unit, onBack: () -> Unit) = SettingsPageScaffold(SettingsPage.BACKGROUND.title, onBack) {
    StatusLine(state.status(SettingsPage.BACKGROUND))
    Explanation("To answer at any time, Dark Lord has to keep running while the phone is asleep. Android shows a notification while it does.")
    RowGroup {
        AccessRow("Notifications", "Required for it to keep running", state.notificationsAllowed, "Open", onOpenNotifications)
        AccessRow("Unrestricted battery", "Stops Android from pausing it", state.batteryUnrestricted, onAllow = onOpenBattery)
    }
    if (!state.running && state.notificationsAllowed) Button(onClick = onStart) { Text("Start now") }
}
