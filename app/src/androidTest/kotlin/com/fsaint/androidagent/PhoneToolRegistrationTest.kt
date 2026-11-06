package com.fsaint.androidagent

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.fsaint.androidagent.policy.ScopedToolRouter
import com.fsaint.androidagent.runtime.PhoneToolContracts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith

/** Verify the real Android application's assembled handler map, including its media overrides. */
@RunWith(AndroidJUnit4::class)
class PhoneToolRegistrationTest {
    @Test fun everyRegisteredHandlerHasAnExplicitModelContract() {
        val app = ApplicationProvider.getApplicationContext<DarkLordApplication>()
        // Inspect the real registration without adding a production API solely for testing.
        val getter = DarkLordApplication::class.java.getDeclaredMethod("getAgentTools").apply { isAccessible = true }
        val router = getter.invoke(app) as ScopedToolRouter
        assertEquals("Contracts must exactly match installed phone handlers", router.availableToolIds, PhoneToolContracts.ids)
        router.availableToolIds.forEach { id -> assertNotNull("Missing phone contract: $id", PhoneToolContracts.definition(id)) }
    }
}
