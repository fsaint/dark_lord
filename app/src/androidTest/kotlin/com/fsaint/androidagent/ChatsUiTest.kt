package com.fsaint.androidagent

import android.content.Intent
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.platform.WindowRecomposerFactory
import androidx.compose.ui.platform.WindowRecomposerPolicy
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.Assume.assumeTrue

/** Run only on a disposable emulator; provisions a fixture owner there. */
@OptIn(InternalComposeUiApi::class)
class ChatsUiTest {
    @get:Rule val compose = createEmptyComposeRule()

    /** The screen updates on its own schedule here, as in the real app, so wait for each thing before using it. */
    private fun await(matcher: SemanticsMatcher): SemanticsNodeInteraction {
        compose.waitUntil(10_000) { compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }
        return compose.onAllNodes(matcher)[0]
    }
    private fun awaitGone(matcher: SemanticsMatcher) = compose.waitUntil(10_000) { compose.onAllNodes(matcher).fetchSemanticsNodes().isEmpty() }

    @Test fun namedChatsOutsideArchiveAndSettingsNavigation() {
        assumeTrue("This fixture test must never mutate a physical phone", android.os.Build.HARDWARE in setOf("ranchu", "goldfish"))
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val app = context.applicationContext as DarkLordApplication
        val title = "Travel ${System.currentTimeMillis()}"
        runBlocking {
            if (app.principals.owner() == null) app.principals.provisionInitialOwner("+15555550123")
            app.outsideChat()
        }
        // The test rule's own recomposer lets a database update redraw on a background thread, which crashes or
        // corrupts the screen at random. Use the app's main-thread one.
        WindowRecomposerPolicy.withFactory(WindowRecomposerFactory.LifecycleAware) { ActivityScenario.launch<MainActivity>(Intent(context, MainActivity::class.java)).use { scenario ->
            await(hasText("Side button chat")).performClick()
            await(hasText("Hold the side button to talk. Press it twice to ask about a photo."))
            await(hasContentDescription("More options")).performClick()
            await(hasText("Start over")).performClick()
            awaitGone(hasText("Start over"))
            await(hasContentDescription("Back")).performClick()
            await(hasText("Finished ·", substring = true))
            await(hasContentDescription("New chat")).performClick()
            await(hasText("Try asking"))
            await(hasContentDescription("More options")).performClick()
            await(hasText("Rename")).performClick()
            await(hasText("Chat name")).performTextReplacement(title)
            await(hasText(title) and hasSetTextAction())
            await(hasText("Save")).performClick()
            awaitGone(hasText("Chat name"))
            await(hasText("Message")).performTextInput("Keep this draft")
            await(hasText("Keep this draft"))
            runBlocking {
                val owner = requireNotNull(app.principals.owner())
                val chat = app.chats.list(owner.id).single { it.title == title }
                app.chats.begin(owner.id, chat.id, "fixture-${chat.id}", "Remember the blue suitcase", "LOCAL_API")
                app.chats.finish(owner.id, "fixture-${chat.id}", "The suitcase is blue.", "COMPLETE")
            }
            await(hasText("The suitcase is blue."))
            await(hasText("Keep this draft"))
            await(hasContentDescription("More options")).performClick()
            await(hasText("Settings")).performClick()
            await(hasText("Ways to reach it"))
            await(hasContentDescription("Back")).performClick()
            await(hasText(title))
            await(hasText("Keep this draft"))
            scenario.recreate()
            await(hasText("The suitcase is blue."))
            await(hasText("Keep this draft"))
        } }
    }
}
