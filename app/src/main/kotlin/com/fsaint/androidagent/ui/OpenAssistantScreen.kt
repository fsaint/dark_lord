package com.fsaint.androidagent.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Card
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.Switch
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.HorizontalDivider
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.fsaint.androidagent.BackgroundRuntimeSettingsCard

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OpenAssistantScreen(
    onRequestAssistantRole: () -> Unit,
    onRequestCapabilityPermissions: () -> Unit,
    onRequestScreenCapture: (() -> Unit)? = null,
    onOpenPrincipalSettings: () -> Unit = {},
    onOpenNotificationListenerSettings: () -> Unit = {},
    onOpenDiagnostics: () -> Unit = {},
    onSaveOpenAiKey: (String) -> Unit = {},
    currentModel: String = "",
    onSaveModel: (String) -> Unit = {},
    onSaveTelegramToken: (String) -> Unit = {},
    onSaveTelegramOwnerChatId: (String) -> Unit = {},
    onOpenMcpSettings: () -> Unit = {},
    onOpenBackgroundRuntimeSettings: () -> Unit = {},
    onOpenRuntimeNotificationSettings: () -> Unit = {},
    localChatApiEnabled: Boolean = false,
    localChatApiAvailable: Boolean = false,
    onLocalChatApiEnabledChange: (Boolean) -> Unit = {},
    onOpenChats: () -> Unit = {},
) {
    var apiKey by remember { mutableStateOf("") }
    var model by remember(currentModel) { mutableStateOf(currentModel) }
    var telegramToken by remember { mutableStateOf("") }
    var telegramOwnerChatId by remember { mutableStateOf("") }
    DarkLordTheme {
        Scaffold(
            topBar = { TopAppBar(title = { Text("Settings") }, navigationIcon = { androidx.compose.material3.TextButton(onClick = onOpenChats) { Text("Chats") } }) },
        ) { insets ->
            Column(
                modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).navigationBarsPadding()
                    .padding(insets).padding(horizontal = 20.dp, vertical = 16.dp).widthIn(max = 640.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                horizontalAlignment = Alignment.Start,
            ) {
                Text("Your private phone agent", style = MaterialTheme.typography.headlineSmall)
                Text("Invoke Dark Lord from the Side button, SMS, or voice. Actions stay inside the permissions you grant.", style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Owner setup", style = MaterialTheme.typography.titleLarge)
                        Text("Start here: designate yourself as the owner before adding keys or using communications features.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        OutlinedButton(onClick = onOpenPrincipalSettings, modifier = Modifier.fillMaxWidth()) {
                            Text("Set owner and communications")
                        }
                    }
                }
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Model connection", style = MaterialTheme.typography.titleLarge)
                        Text("Set up an owner-only OpenAI key. It is encrypted locally and never included in diagnostics or messages.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        OutlinedTextField(
                            value = apiKey,
                            onValueChange = { apiKey = it },
                            label = { Text("OpenAI API key") },
                            placeholder = { Text("sk-…") },
                            visualTransformation = PasswordVisualTransformation(),
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true,
                        )
                        Button(onClick = { onSaveOpenAiKey(apiKey); apiKey = "" }, modifier = Modifier.fillMaxWidth(), enabled = apiKey.isNotBlank()) { Text("Save model key") }
                        OutlinedTextField(
                            value = model,
                            onValueChange = { model = it },
                            label = { Text("OpenAI model") },
                            placeholder = { Text("gpt-5") },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true,
                        )
                        Button(onClick = { onSaveModel(model) }, modifier = Modifier.fillMaxWidth(), enabled = model.isNotBlank() && model.trim() != currentModel) { Text("Save model") }
                        OutlinedTextField(
                            value = telegramToken,
                            onValueChange = { telegramToken = it },
                            label = { Text("Telegram bot token") },
                            placeholder = { Text("123456:…") },
                            visualTransformation = PasswordVisualTransformation(),
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true,
                        )
                        OutlinedButton(
                            onClick = { onSaveTelegramToken(telegramToken); telegramToken = "" },
                            modifier = Modifier.fillMaxWidth(),
                            enabled = telegramToken.isNotBlank(),
                        ) { Text("Save Telegram bot token") }
                        OutlinedTextField(
                            value = telegramOwnerChatId,
                            onValueChange = { telegramOwnerChatId = it },
                            label = { Text("Telegram owner chat ID") },
                            placeholder = { Text("Numeric ID from Telegram") },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true,
                        )
                        OutlinedButton(
                            onClick = { onSaveTelegramOwnerChatId(telegramOwnerChatId); telegramOwnerChatId = "" },
                            modifier = Modifier.fillMaxWidth(),
                            enabled = telegramOwnerChatId.isNotBlank(),
                        ) { Text("Save Telegram owner ID") }
                    }
                }
                HorizontalDivider()
                Text("Device access", style = MaterialTheme.typography.titleLarge)
                Button(onClick = onRequestAssistantRole, modifier = Modifier.fillMaxWidth()) { Text("Make Dark Lord your Assistant") }
                OutlinedButton(onClick = onRequestCapabilityPermissions, modifier = Modifier.fillMaxWidth()) { Text("Grant microphone, camera, and SMS") }
                OutlinedButton(onClick = onOpenNotificationListenerSettings, modifier = Modifier.fillMaxWidth()) {
                    Text("Allow Dark Lord to read notifications")
                }
                if (onRequestScreenCapture != null) {
                    OutlinedButton(onClick = onRequestScreenCapture, modifier = Modifier.fillMaxWidth()) { Text("Allow one screen capture") }
                }
                BackgroundRuntimeSettingsCard(
                    onOpenSettings = onOpenBackgroundRuntimeSettings,
                    onOpenNotificationSettings = onOpenRuntimeNotificationSettings,
                )
                OutlinedButton(onClick = onOpenMcpSettings, modifier = Modifier.fillMaxWidth()) { Text("MCP server settings") }
                if (localChatApiAvailable) Card(modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Local chat API", style = MaterialTheme.typography.titleLarge)
                        Text("Development-only HTTP chat on 127.0.0.1:8765. No authentication. Use adb port forwarding for testing and turn it off when finished.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                        androidx.compose.foundation.layout.Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                            Text(if (localChatApiEnabled) "Enabled" else "Disabled")
                            Switch(checked = localChatApiEnabled, onCheckedChange = onLocalChatApiEnabledChange)
                        }
                    }
                }
                OutlinedButton(onClick = onOpenDiagnostics, modifier = Modifier.fillMaxWidth(), colors = ButtonDefaults.outlinedButtonColors()) { Text("Diagnostics") }
            }
        }
    }
}
