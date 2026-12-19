package com.fsaint.androidagent.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.fsaint.androidagent.data.McpConfigurationEntity
import com.fsaint.androidagent.mcp.McpConnectionState
import kotlinx.coroutines.launch

data class McpServerDraft(val name: String, val endpoint: String, val oauthTokenEndpoint: String, val clientId: String)

@Composable
fun McpSettingsScreen(
    configurations: List<McpConfigurationEntity>,
    onAdd: suspend (McpServerDraft) -> Result<Unit>,
    onDelete: suspend (String) -> Unit,
    onBack: () -> Unit,
    connectionStates: Map<String, McpConnectionState> = emptyMap(),
    onRefresh: suspend (String) -> Unit = {},
) {
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf("") }
    var endpoint by remember { mutableStateOf("") }
    var message by remember { mutableStateOf<String?>(null) }
    SettingsPageScaffold(SettingsPage.SERVICES.title, onBack) {
        Explanation("MCP servers give Dark Lord new abilities, such as your email or calendar. Servers that need you to sign in, like Helm, can't be connected yet.")
        configurations.forEach { config ->
            val address = config.configuration.toString(Charsets.UTF_8).substringBefore('\u0000').substringBefore('?')
            ServiceCard(config.name, address, connectionStates[config.id] ?: McpConnectionState(),
                onRefresh = { scope.launch { runCatching { onRefresh(config.id) }.onFailure { message = "Could not check ${config.name}." } } },
                onRemove = { scope.launch { runCatching { onDelete(config.id) }.onFailure { message = "Could not remove ${config.name}." } } })
        }
        SectionTitle("Add a service")
        OutlinedTextField(name, { name = it }, label = { Text("Name") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
        OutlinedTextField(endpoint, { endpoint = it }, label = { Text("Server address") }, supportingText = { Text("Starts with https://") },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri), modifier = Modifier.fillMaxWidth(), singleLine = true)
        Button(enabled = name.isNotBlank() && endpoint.trim().startsWith("https://"), onClick = {
            scope.launch {
                onAdd(McpServerDraft(name.trim(), endpoint.trim(), "", ""))
                    .onSuccess { name = ""; endpoint = ""; message = "Saved. Checking what it can do…" }
                    .onFailure { message = it.message ?: "Could not save the service." }
            }
        }) { Text("Add service") }
        message?.let { Text(it, color = MaterialTheme.colorScheme.primary) }
    }
}

@Composable
private fun ServiceCard(name: String, address: String, state: McpConnectionState, onRefresh: () -> Unit, onRemove: () -> Unit) {
    var showTools by remember { mutableStateOf(false) }
    Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerLow, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(name, style = MaterialTheme.typography.titleMedium)
            Text(address, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            StatusLine(PageStatus(state.message, when (state.status) { "READY" -> Health.GOOD; "SAVED", "CONNECTING", "NO_TOOLS" -> Health.OFF; else -> Health.ATTENTION }))
            state.checkedAt?.let { Text("Checked ${java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT, java.text.DateFormat.SHORT).format(java.util.Date(it))}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            if (showTools) Text(state.toolNames.joinToString("\n"), style = MaterialTheme.typography.bodySmall)
            Row {
                if (state.toolNames.isNotEmpty()) TextButton(onClick = { showTools = !showTools }) { Text(if (showTools) "Hide tools" else "Show ${state.toolNames.size} tools") }
                TextButton(enabled = state.status != "CONNECTING", onClick = onRefresh) { Text("Check") }
                TextButton(onClick = onRemove) { Text("Remove") }
            }
        }
    }
}

fun encodeMcpDraft(draft: McpServerDraft): ByteArray = "${draft.endpoint}\u0000${draft.oauthTokenEndpoint}\u0000${draft.clientId}".toByteArray()
