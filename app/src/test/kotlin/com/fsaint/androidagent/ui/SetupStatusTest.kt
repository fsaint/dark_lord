package com.fsaint.androidagent.ui

import com.fsaint.androidagent.ModelConnection
import com.fsaint.androidagent.ModelProvider
import com.fsaint.androidagent.chat.titleFrom
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SetupStatusTest {
    private val ready = SetupState(
        ownerNumber = "+14155550100",
        model = ModelConnection(ModelProvider.CLAUDE, savedKeys = setOf(ModelProvider.CLAUDE)),
        telegramTokenSaved = true, telegramOwnerId = "42", telegramLink = TelegramLink.Connected,
        granted = (PhoneFeature.entries.flatMap { it.permissions } + SMS_PERMISSIONS).toSet(),
        defaultSmsApp = true, defaultAssistant = true, notificationsAllowed = true, batteryUnrestricted = true, running = true,
    )

    @Test fun aFinishedPhoneHasNothingLeftToDo() {
        assertEquals(emptyList(), ready.tasks())
        listOf(SettingsPage.TEXTS, SettingsPage.TELEGRAM, SettingsPage.VOICE, SettingsPage.MODEL, SettingsPage.ACCESS, SettingsPage.BACKGROUND, SettingsPage.PEOPLE)
            .forEach { assertEquals(Health.GOOD, ready.status(it).health, it.name) }
    }

    @Test fun aNewPhoneStartsWithTheOwnerThenTheKey() {
        assertEquals(listOf(SettingsPage.PEOPLE, SettingsPage.MODEL), SetupState().tasks().take(2).map { it.page })
    }

    @Test fun everyTaskIsAboutAnAreaThatAlsoLooksUnfinished() {
        SetupState().tasks().forEach { task -> assertTrue(SetupState().status(task.page).health != Health.GOOD, task.title) }
    }

    @Test fun choosingAProviderWithoutAKeySaysWhoAnswersInstead() {
        val state = ready.copy(model = ModelConnection(ModelProvider.CLAUDE, savedKeys = setOf(ModelProvider.OPENAI)))
        assertEquals("Add your Claude key", state.tasks().single().title)
        assertEquals("No Claude key. OpenAI answers.", state.status(SettingsPage.MODEL).text)
    }

    @Test fun aRejectedTelegramTokenIsNotShownAsConnected() {
        val state = ready.copy(telegramLink = TelegramLink.Problem(telegramProblem(401)))
        assertEquals("Fix Telegram", state.tasks().single().title)
        assertEquals(Health.ATTENTION, state.status(SettingsPage.TELEGRAM).health)
    }

    @Test fun anotherMessagingAppDoesNotBlockTexts() {
        val state = ready.copy(defaultSmsApp = false)
        assertEquals(emptyList(), state.tasks())
        assertEquals(Health.GOOD, state.status(SettingsPage.TEXTS).health)
    }

    @Test fun aStoppedAgentNeverClaimsToBeReadyForMessages() {
        val stopped = ready.copy(running = false)
        listOf(SettingsPage.TEXTS, SettingsPage.TELEGRAM, SettingsPage.BACKGROUND).forEach { assertEquals("Stopped", stopped.status(it).text) }
    }

    @Test fun phoneNumbersCanBeWrittenTheUsualWay() {
        assertEquals("+14155550100", phoneNumber(" +1 (415) 555-0100 "))
        assertEquals(null, phoneNumber("415-555-0100"))
    }

    @Test fun theFirstMessageNamesTheChat() {
        assertEquals("Where is the phone?", titleFrom("  Where is the phone?\nthanks"))
        assertEquals("Take a 15 second video of the front…", titleFrom("Take a 15 second video of the front door, then send it to me"))
    }
}
