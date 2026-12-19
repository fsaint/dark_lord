package com.fsaint.androidagent.ui

import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import com.fsaint.androidagent.diagnostics.DiagnosticsRepository

/** Read-only health details, plus the tools used for testing. */
@Composable
fun DebugScreen(
    repository: DiagnosticsRepository,
    onBack: () -> Unit,
    onRequestScreenCapture: (() -> Unit)? = null,
    localChatApiAvailable: Boolean = false,
    localChatApiEnabled: Boolean = false,
    onLocalChatApiEnabledChange: (Boolean) -> Unit = {},
) {
    val snapshot = remember(repository) { repository.snapshot() }
    SettingsPageScaffold(SettingsPage.ADVANCED.title, onBack) {
        if (onRequestScreenCapture != null) {
            SectionTitle("Screen")
            Explanation("Android asks every time before Dark Lord may see the screen. This allows the next capture only.")
            OutlinedButton(onClick = onRequestScreenCapture) { Text("Allow one screen capture") }
        }
        if (localChatApiAvailable) {
            SectionTitle("Testing")
            RowGroup {
                ListItem(
                    headlineContent = { Text("Local chat API") },
                    supportingContent = { Text("Lets a connected computer, or any app on this phone, talk to Dark Lord without a password. Turn it off when you finish testing.") },
                    trailingContent = { Switch(checked = localChatApiEnabled, onCheckedChange = onLocalChatApiEnabledChange) },
                    colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                )
            }
        }
        SectionTitle("Diagnostics")
        Explanation("Private values are hidden.")
        snapshot.capabilities.forEach { Text("${it.id}: ${if (it.available) "available" else "unavailable"}") }
        Text("Recent events: ${snapshot.events.size}")
        snapshot.events.take(10).forEach { Text("${it.type} (${it.source})", style = MaterialTheme.typography.bodySmall) }
    }
}
