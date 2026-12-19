package com.fsaint.androidagent.chat

import android.graphics.BitmapFactory
import android.text.format.DateUtils
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.fsaint.androidagent.DarkLordApplication
import com.fsaint.androidagent.R
import com.fsaint.androidagent.runtime.Chat
import com.fsaint.androidagent.runtime.ChatMessage
import com.fsaint.androidagent.ui.AppIcon
import com.fsaint.androidagent.ui.DarkLordTheme
import com.fsaint.androidagent.voice.VoiceTurnState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val NEW_CHAT = "New chat"
private val EXAMPLES = listOf("Where is the phone?", "Take a 15 second video and send it to me", "Turn on the flashlight", "What can you do?")

/** The stored name is older than the wording shown to the owner. */
private val Chat.displayTitle get() = if (outside || title == "Outside chat") "Side button chat" else title

/** A first message names the chat, so starting one never asks for a name. */
internal fun titleFrom(message: String): String {
    val line = message.trim().lineSequence().first().trim()
    return if (line.length <= 40) line else line.take(40).substringBeforeLast(' ').trimEnd() + "…"
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatsScreen(app: DarkLordApplication, initialChatId: String? = null, openOutside: Boolean = false, onSettings: () -> Unit) {
    var ownerId by remember { mutableStateOf<String?>(null) }
    var selected by rememberSaveable { mutableStateOf(initialChatId) }
    var needsSetup by remember { mutableStateOf(false) }
    LaunchedEffect(app) {
        try {
            val outside = app.outsideChat()
            ownerId = outside.ownerId
            if (openOutside && selected == null) selected = outside.id
        } catch (_: Exception) { needsSetup = true }
    }
    DarkLordTheme {
        val owner = ownerId
        if (owner != null) ChatHome(app, owner, selected, { selected = it }, onSettings)
        else Scaffold { padding ->
            if (needsSetup) Column(Modifier.fillMaxSize().padding(padding).padding(24.dp), verticalArrangement = Arrangement.Center) {
                Text("Dark Lord", style = MaterialTheme.typography.displaySmall)
                Spacer(Modifier.height(12.dp))
                Text("A private assistant that runs this phone for you. Ask it by text, on Telegram, or out loud.", style = MaterialTheme.typography.bodyLarge)
                Spacer(Modifier.height(24.dp))
                Button(onClick = onSettings) { Text("Set it up") }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ChatHome(app: DarkLordApplication, ownerId: String, selected: String?, select: (String?) -> Unit, onSettings: () -> Unit) {
    val chats by remember(ownerId) { app.chats.observe(ownerId) }.collectAsState(null)
    val scope = rememberCoroutineScope()
    var renaming by rememberSaveable { mutableStateOf(false) }
    var menuOpen by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var canAnswer by remember { mutableStateOf(true) }
    LaunchedEffect(selected) { canAnswer = app.modelConnection().savedKeys.isNotEmpty() }
    val chat = chats?.firstOrNull { it.id == selected }
    val currentSelection by rememberUpdatedState(selected)
    val detailState = rememberSaveableStateHolder()
    fun leave() { select(null); error = null }
    fun newSideButtonChat(from: Chat) = scope.launch {
        try {
            val fresh = app.newOutsideChat()
            // A database completion must not undo a Back/navigation action.
            if (currentSelection == from.id) select(fresh.id)
        } catch (_: Exception) { error = "Stop the current request before starting over." }
    }
    BackHandler(selected != null) { leave() }
    Scaffold(
        modifier = Modifier.imePadding(),
        topBar = { TopAppBar(
            title = { Text(if (selected == null) "Dark Lord" else chat?.displayTitle.orEmpty(), maxLines = 1, overflow = TextOverflow.Ellipsis) },
            navigationIcon = { if (selected != null) IconButton(onClick = ::leave) { AppIcon(R.drawable.ic_back, "Back") } },
            actions = {
                if (chat != null) Box {
                    IconButton(onClick = { menuOpen = true }) { AppIcon(R.drawable.ic_more, "More options") }
                    DropdownMenu(menuOpen, { menuOpen = false }) {
                        if (chat.outside) DropdownMenuItem({ Text("Start over") }, { menuOpen = false; newSideButtonChat(chat) })
                        else DropdownMenuItem({ Text("Rename") }, { menuOpen = false; renaming = true })
                        DropdownMenuItem({ Text("Settings") }, { menuOpen = false; onSettings() })
                    }
                } else IconButton(onClick = onSettings) { AppIcon(R.drawable.ic_settings, "Settings") }
            },
        ) },
        floatingActionButton = {
            if (selected == null) ExtendedFloatingActionButton(
                onClick = { scope.launch { try { select(app.chats.create(ownerId, NEW_CHAT).id) } catch (_: Exception) { error = "Could not start a chat." } } },
                // The button hides its text from screen readers and expects the icon to carry the name.
                icon = { AppIcon(R.drawable.ic_add, NEW_CHAT) }, text = { Text(NEW_CHAT) },
            )
        },
    ) { insets ->
        Box(Modifier.fillMaxSize().padding(insets), contentAlignment = Alignment.TopCenter) {
            Column(Modifier.widthIn(max = 840.dp).fillMaxSize()) {
                if (!canAnswer) Surface(color = MaterialTheme.colorScheme.errorContainer, modifier = Modifier.fillMaxWidth()) {
                    Row(Modifier.padding(start = 16.dp, end = 8.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("Dark Lord can't answer without an AI key.", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                        TextButton(onClick = onSettings) { Text("Set up") }
                    }
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(16.dp)) }
                when {
                    // Each test request from a computer leaves a finished chat behind; they would bury the real ones.
                    selected == null -> ChatList(chats.orEmpty().filterNot { it.archived && it.title == "Local API" }, select)
                    chat != null -> detailState.SaveableStateProvider(chat.id) { ChatDetail(app, ownerId, chat) }
                }
            }
        }
    }
    if (renaming && chat != null) {
        var name by rememberSaveable(chat.id) { mutableStateOf(chat.title) }
        AlertDialog(
            onDismissRequest = { renaming = false },
            title = { Text("Rename chat") },
            text = { OutlinedTextField(name, { name = it.take(100) }, label = { Text("Chat name") }, singleLine = true) },
            confirmButton = { TextButton(enabled = name.isNotBlank(), onClick = { scope.launch {
                try { app.chats.rename(ownerId, chat.id, name) } catch (_: Exception) { error = "Could not rename the chat." }
                renaming = false
            } }) { Text("Save") } },
            dismissButton = { TextButton(onClick = { renaming = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun ChatList(chats: List<Chat>, select: (String?) -> Unit) {
    val now = System.currentTimeMillis()
    LazyColumn(contentPadding = PaddingValues(bottom = 96.dp)) {
        items(chats, key = { it.id }) { item ->
            ListItem(
                headlineContent = { Text(item.displayTitle, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                supportingContent = { Text(when {
                    item.outside -> "Photos and voice from the side button"
                    item.archived -> "Finished · ${ago(item, now).replaceFirstChar(Char::lowercase)}"
                    else -> ago(item, now)
                }) },
                trailingContent = { AppIcon(R.drawable.ic_chevron, null) },
                modifier = Modifier.clickable { select(item.id) },
            )
        }
    }
}

private fun ago(chat: Chat, now: Long) = if (now - chat.updatedAt < DateUtils.MINUTE_IN_MILLIS) "Just now" else DateUtils.getRelativeTimeSpanString(chat.updatedAt, now, DateUtils.MINUTE_IN_MILLIS).toString()

@Composable
private fun ColumnScope.ChatDetail(app: DarkLordApplication, ownerId: String, chat: Chat) {
    val messages by remember(chat.id) { app.chats.observeMessages(ownerId, chat.id) }.collectAsState(null)
    val requests by remember(chat.id) { app.chats.observeRequests(ownerId, chat.id) }.collectAsState(emptyList())
    val textStates by app.textChats.states.collectAsState()
    val voice by app.voiceTurn.state.collectAsState()
    val photo by app.photoConversations.state.collectAsState()
    val speaking by app.interactions.speaking.collectAsState()
    val scope = rememberCoroutineScope()
    var draft by rememberSaveable(chat.id) { mutableStateOf("") }
    var selectedPhoto by rememberSaveable(chat.id) { mutableStateOf<String?>(null) }
    val photoBusy = photo?.let { it.chatId == chat.id && !it.terminal } == true
    val voiceBusy = chat.outside && voice != VoiceTurnState.Idle && voice !is VoiceTurnState.Error
    val busy = requests.any { it.state == "RUNNING" } || textStates[chat.id]?.running == true || photoBusy || voiceBusy || (chat.outside && speaking)
    val shown = messages.orEmpty().filter { it.role != "tool" }
    val scroll = rememberLazyListState()
    LaunchedEffect(chat.id, shown.size) { if (shown.isNotEmpty()) scroll.animateScrollToItem(shown.lastIndex) }

    if (messages != null && shown.isEmpty()) {
        Column(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.Bottom)) {
            if (chat.outside) Text("Hold the side button to talk. Press it twice to ask about a photo.", Modifier.padding(bottom = 16.dp))
            else if (!chat.archived) {
                Text("Try asking", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                EXAMPLES.forEach { example -> SuggestionChip(onClick = { draft = example }, label = { Text(example) }) }
            }
        }
    } else LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = scroll, verticalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(16.dp)) {
        items(shown, key = { it.id }) { message -> MessageBubble(app, chat.id, message, selectedPhoto) { selectedPhoto = it } }
    }

    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
        if (busy) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
            Text(when {
                chat.outside && speaking -> "Speaking…"
                voiceBusy -> when (voice) { VoiceTurnState.Listening -> "Listening…"; VoiceTurnState.Recovering -> "Reconnecting speech…"; VoiceTurnState.Finalizing -> "Finishing listening…"; is VoiceTurnState.Responding -> "Speaking…"; else -> "Thinking…" }
                photoBusy -> photo!!.text
                else -> "Working on it…"
            }, style = MaterialTheme.typography.bodyMedium)
        }
        textStates[chat.id]?.error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }
        if (!busy && requests.any { it.id == messages?.lastOrNull()?.requestId && it.state == "INTERRUPTED" }) Text("This was interrupted. Ask again to continue.", style = MaterialTheme.typography.bodyMedium)
        if (selectedPhoto != null) InputChip(selected = true, onClick = { selectedPhoto = null }, label = { Text("Asking about an earlier photo. Tap to use the latest.") })
    }
    if (chat.archived) Text("This chat is finished. Start a new one to keep talking.", Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
    else Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 12.dp), verticalAlignment = Alignment.Bottom) {
        OutlinedTextField(draft, { draft = it.take(16_384) }, placeholder = { Text("Message") }, shape = RoundedCornerShape(24.dp), modifier = Modifier.weight(1f), maxLines = 5)
        // The same spot sends or stops, since only one of them is ever possible.
        if (busy) IconButton(onClick = { if (chat.outside) app.beginLocalInteraction(); app.textChats.stop(chat.id) }, modifier = Modifier.padding(4.dp)) { AppIcon(R.drawable.ic_stop, "Stop") }
        else IconButton(enabled = draft.isNotBlank(), modifier = Modifier.padding(4.dp), onClick = {
            val text = draft
            if (app.textChats.send(chat.id, text, selectedPhoto)) {
                draft = ""
                if (chat.title == NEW_CHAT) scope.launch { runCatching { app.chats.rename(ownerId, chat.id, titleFrom(text)) } }
            }
        }) { AppIcon(R.drawable.ic_send, "Send") }
    }
}

@Composable
private fun MessageBubble(app: DarkLordApplication, chatId: String, message: ChatMessage, selectedPhoto: String?, selectPhoto: (String) -> Unit) {
    if (message.role == "status") {
        Text(message.text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.fillMaxWidth())
        return
    }
    val mine = message.role == "user"
    Box(Modifier.fillMaxWidth(), contentAlignment = if (mine) Alignment.CenterEnd else Alignment.CenterStart) {
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = if (mine) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
            modifier = Modifier.padding(start = if (mine) 48.dp else 0.dp, end = if (mine) 0.dp else 48.dp),
        ) {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(message.text)
                message.artifactId?.let { id ->
                    val bitmap by produceState<ImageBitmap?>(null, chatId, id) {
                        value = withContext(Dispatchers.IO) {
                            runCatching { app.readChatPhoto(chatId, id)?.let { bytes -> BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = 2 })?.asImageBitmap() } }.getOrNull()
                        }
                    }
                    if (bitmap != null) Image(bitmap!!, contentDescription = "Photo in this conversation", contentScale = ContentScale.Fit, modifier = Modifier.heightIn(max = 280.dp).clip(RoundedCornerShape(12.dp)))
                    else Text("Photo preview unavailable", style = MaterialTheme.typography.bodySmall)
                    FilterChip(selected = selectedPhoto == id, onClick = { selectPhoto(id) }, label = { Text("Ask about this photo") })
                }
            }
        }
    }
}
