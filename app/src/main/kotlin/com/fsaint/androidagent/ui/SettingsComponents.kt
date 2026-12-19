package com.fsaint.androidagent.ui

import androidx.activity.compose.BackHandler
import androidx.annotation.DrawableRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.fsaint.androidagent.R

@Composable
internal fun AppIcon(@DrawableRes id: Int, description: String?) = Icon(painterResource(id), contentDescription = description)

/** One settings page: a title, a way back, and content in a readable column. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SettingsPageScaffold(title: String, onBack: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    BackHandler(onBack = onBack)
    DarkLordTheme {
        Scaffold(
            modifier = Modifier.imePadding(),
            topBar = { TopAppBar(title = { Text(title) }, navigationIcon = { IconButton(onClick = onBack) { AppIcon(R.drawable.ic_back, "Back") } }) },
        ) { insets ->
            Box(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(insets), contentAlignment = Alignment.TopCenter) {
                Column(
                    Modifier.widthIn(max = 640.dp).fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 4.dp, bottom = 32.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    content = content,
                )
            }
        }
    }
}

@Composable
internal fun SectionTitle(text: String) = Text(
    text, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary,
    modifier = Modifier.padding(top = 12.dp).semantics { heading() },
)

@Composable
internal fun Explanation(text: String) = Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)

@Composable
internal fun healthColor(health: Health) = when (health) {
    Health.GOOD -> MaterialTheme.colorScheme.primary
    Health.ATTENTION -> MaterialTheme.colorScheme.error
    Health.OFF -> MaterialTheme.colorScheme.outline
}

/** The dot only supports the words beside it; status is never told by colour alone. */
@Composable
internal fun StatusLine(status: PageStatus) = Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
    Surface(Modifier.size(8.dp), shape = CircleShape, color = healthColor(status.health)) {}
    Text(status.text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** Opens a settings page and says how that area is doing. */
@Composable
internal fun PageRow(title: String, status: PageStatus, onClick: () -> Unit) = ListItem(
    headlineContent = { Text(title) },
    supportingContent = { StatusLine(status) },
    trailingContent = { AppIcon(R.drawable.ic_chevron, null) },
    colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    modifier = Modifier.clickable(onClick = onClick),
)

/** Something that is either allowed or has a button to allow it. */
@Composable
internal fun AccessRow(title: String, detail: String, allowed: Boolean, action: String = "Allow", onAllow: () -> Unit) = ListItem(
    headlineContent = { Text(title) },
    supportingContent = { Text(detail) },
    trailingContent = {
        if (allowed) Text(if (action == "Set" || action == "Add") "Done" else "Allowed", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        else FilledTonalButton(onClick = onAllow) { Text(action) }
    },
    colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
)

/** Groups related rows into one rounded block. */
@Composable
internal fun RowGroup(content: @Composable ColumnScope.() -> Unit) =
    Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerLow, modifier = Modifier.fillMaxWidth()) { Column(content = content) }
