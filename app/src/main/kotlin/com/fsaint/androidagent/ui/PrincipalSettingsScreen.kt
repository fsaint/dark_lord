package com.fsaint.androidagent.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.fsaint.androidagent.model.PrincipalRole
import com.fsaint.androidagent.policy.Principal
import com.fsaint.androidagent.policy.PrincipalDirectory
import kotlinx.coroutines.launch

data class CommunicationsAccessStatus(
    val smsRoleHeld: Boolean,
    val dialerRoleHeld: Boolean,
    val notificationListenerEnabled: Boolean,
    val postNotificationsPermissionGranted: Boolean,
    val capabilityPermissionsGranted: Boolean,
)

/** Who gives orders, and who else the agent recognizes. */
@Composable
fun PrincipalSettingsScreen(
    principals: PrincipalDirectory,
    owner: Principal?,
    onProvisionOwner: suspend (String) -> Result<Principal>,
    onBack: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var reload by remember { mutableIntStateOf(0) }
    var known by remember { mutableStateOf(emptyList<Principal>()) }
    var currentOwner by remember(owner) { mutableStateOf(owner) }
    var number by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(reload) { known = principals.list().filter { it.role == PrincipalRole.KNOWN } }

    SettingsPageScaffold(SettingsPage.PEOPLE.title, onBack) {
        if (currentOwner == null) {
            OwnerSetup { e164 -> onProvisionOwner(e164).onSuccess { currentOwner = it; reload++ } }
            return@SettingsPageScaffold
        }
        SectionTitle("You")
        RowGroup {
            ListItem(
                headlineContent = { Text(currentOwner?.e164 ?: "Owner set") },
                supportingContent = { Text("Dark Lord does what this number asks") },
                colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
            )
        }
        SectionTitle("People it recognizes")
        Explanation("They can't use your phone's features, even if they ask.")
        if (known.isNotEmpty()) RowGroup {
            known.forEach { person ->
                ListItem(
                    headlineContent = { Text(person.e164 ?: person.id) },
                    trailingContent = { person.e164?.let { e164 -> TextButton(onClick = { scope.launch { principals.removeKnown(e164); reload++ } }) { Text("Remove") } } },
                    colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                )
            }
        }
        PhoneNumberField("Add a phone number", number, error) { number = it; error = null }
        Button(enabled = number.isNotBlank(), onClick = {
            val e164 = phoneNumber(number)
            if (e164 == null) { error = INVALID_NUMBER; return@Button }
            scope.launch {
                if (principals.owner()?.e164 == e164) { error = "That's your own number."; return@launch }
                runCatching { principals.upsert(Principal("known:$e164", e164, PrincipalRole.KNOWN)) }
                    .onSuccess { number = ""; reload++ }
                    .onFailure { error = "That number is already added." }
            }
        }) { Text("Add person") }
    }
}

@Composable
private fun OwnerSetup(provision: suspend (String) -> Result<Principal>) {
    val scope = rememberCoroutineScope()
    var number by remember { mutableStateOf("") }
    var confirmed by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    Text("What's your phone number?", style = MaterialTheme.typography.headlineSmall)
    Explanation("The phone you text from, not this one. Dark Lord takes orders only from it, and you can't change it here later.")
    PhoneNumberField("Your phone number", number, error, enabled = !saving) { number = it; error = null }
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(confirmed, enabled = !saving, role = Role.Checkbox) { confirmed = it; error = null },
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Checkbox(confirmed, onCheckedChange = null, enabled = !saving)
        Text("This is my number")
    }
    Button(enabled = confirmed && !saving, onClick = {
        val e164 = phoneNumber(number)
        if (e164 == null) { error = INVALID_NUMBER; return@Button }
        saving = true
        scope.launch {
            provision(e164).onFailure { error = it.message ?: "Could not save your number." }
            saving = false
        }
    }) { Text(if (saving) "Saving…" else "Save my number") }
}

@Composable
private fun PhoneNumberField(label: String, value: String, error: String?, enabled: Boolean = true, onChange: (String) -> Unit) = OutlinedTextField(
    value, onChange, label = { Text(label) }, enabled = enabled, isError = error != null,
    supportingText = { Text(error ?: "Start with + and the country code, like +1 415 555 0100") },
    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone), modifier = Modifier.fillMaxWidth(), singleLine = true,
)

private const val INVALID_NUMBER = "Start with + and the country code, like +1 415 555 0100"

/** Accepts the spaces, dashes and brackets people write; the stored form has none of them. */
internal fun phoneNumber(text: String): String? = text.filterNot { it.isWhitespace() || it in "-().\u00A0" }.takeIf(Regex("\\+[1-9]\\d{1,14}")::matches)
