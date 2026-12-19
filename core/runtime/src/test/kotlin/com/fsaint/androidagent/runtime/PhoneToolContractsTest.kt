package com.fsaint.androidagent.runtime

import kotlinx.serialization.json.*
import com.fsaint.androidagent.policy.RemoteToolDefinition
import org.junit.jupiter.api.Test
import kotlin.test.*

class PhoneToolContractsTest {
    @Test fun stubToolsAreNotOfferedToTheModel() {
        val stubs = setOf("microphone.stream", "audio.tts", "bluetooth.enable", "wifi.connect", "camera.setZoom", "camera.setFocus", "camera.startPreview", "camera.stopPreview")
        assertTrue(PhoneToolContracts.ids.intersect(stubs).isEmpty(), PhoneToolContracts.ids.intersect(stubs).toString())
    }

    @Test fun smsReplyHasActualDestinationBodyAndOptionalSimInputs() {
        val schema = schema("sms.reply")
        assertEquals(setOf("number", "message", "subscriptionId"), schema.getValue("properties").jsonObject.keys)
        assertEquals(setOf("number", "message"), required(schema))
        assertEquals("integer", schema.getValue("properties").jsonObject.getValue("subscriptionId").jsonObject.getValue("type").jsonPrimitive.content)
    }

    @Test fun cameraMicrophoneAndPythonSettingsAreNotLost() {
        val cases = mapOf(
            "camera.capture" to setOf("cameraId", "maxWidth", "maxHeight", "maxBytes"),
            "camera.startVideo" to setOf("cameraId", "maxWidth", "maxHeight", "maxDurationMs", "maxBytes"),
            "microphone.record" to setOf("durationMs", "sampleRateHz", "maxBytes"),
            "microphone.start" to setOf("sampleRateHz", "maxBytes"),
            "python.run" to setOf("name", "arguments"),
            "jobs.start" to setOf("type", "durationMs", "maxBytes", "cameraId", "maxWidth", "maxHeight", "code", "arguments", "sendWhenDone"),
        )
        cases.forEach { (id, fields) -> assertEquals(fields, schema(id).getValue("properties").jsonObject.keys, id) }
        assertEquals(emptySet(), required(schema("camera.capture")))
        assertEquals(setOf("name"), required(schema("python.run")))
    }

    @Test fun accessibilityRequiresAnExplicitTargetAndSetTextValue() {
        val inspect = schema("accessibility.inspect")
        assertEquals(setOf("packageName"), required(inspect))
        assertEquals(setOf("viewId", "text", "contentDescription"), inspect.getValue("anyOf").jsonArray.flatMap { required(it.jsonObject) }.toSet())
        val action = schema("accessibility.action")
        assertEquals(setOf("packageName", "action"), required(action))
        assertTrue(action.getValue("allOf").toString().contains("SET_TEXT"))
        assertTrue(action.getValue("allOf").toString().contains("value"))
    }

    @Test fun unknownOrUnregisteredToolsAreNeverFabricated() {
        assertNull(PhoneToolContracts.definition("future.tool"))
        assertNull(PhoneToolContracts.definition("sms.send"))
        assertFalse(PhoneToolContracts.isReadOnly("future.tool"))
        assertTrue(PhoneToolContracts.ids.size > 40)
        PhoneToolContracts.ids.forEach { id ->
            val contract = assertNotNull(PhoneToolContracts.definition(id), id)
            assertTrue(contract.description.length > 25, id)
            val schema = Json.parseToJsonElement(contract.inputSchema).jsonObject
            assertEquals(JsonPrimitive(false), schema["additionalProperties"], id)
            assertTrue(schema.getValue("properties").jsonObject.keys.containsAll(required(schema)), id)
            assertEquals(id.replace('.', '_'), contract.name)
        }
    }

    @Test fun onlyObservationalOperationsCanBeRetried() {
        listOf("location.current", "sensors.read", "device.battery", "wifi.scan", "browser.open", "browser.search", "accessibility.inspect", "jobs.status", "artifact.metadata").forEach {
            assertTrue(PhoneToolContracts.isReadOnly(it), it)
        }
        listOf("sms.reply", "telegram.send_photo", "telegram.send_file", "camera.capture", "microphone.record", "python.exec", "python.run", "jobs.start", "audio.volume", "browser.back").forEach {
            assertFalse(PhoneToolContracts.isReadOnly(it), it)
        }
    }

    @Test fun modelExportsAvoidResponsesUnsupportedRootKeywordsWithoutLosingConstraints() {
        val forbidden = setOf("oneOf", "anyOf", "allOf", "enum", "const", "not")
        PhoneToolContracts.ids.forEach { id ->
            val canonical = assertNotNull(PhoneToolContracts.definition(id))
            val exported = assertNotNull(PhoneToolContracts.modelDefinition(id))
            val full = Json.parseToJsonElement(canonical.inputSchema).jsonObject
            val wire = Json.parseToJsonElement(exported.inputSchema).jsonObject
            assertEquals(JsonPrimitive("object"), wire["type"], id)
            assertTrue(wire.keys.intersect(forbidden).isEmpty(), "$id contains an unsupported root constraint")
            assertEquals(full["properties"], wire["properties"], id)
            assertEquals(full["required"], wire["required"], id)
            full.filterKeys { it in forbidden }.forEach { (key, constraint) ->
                assertTrue(exported.description.contains(key), "$id lost $key")
                assertTrue(exported.description.contains(constraint.toString()), "$id lost constraint details")
            }
        }
        assertNull(PhoneToolContracts.modelDefinition("unknown.tool"))
    }

    @Test fun remoteAlternativesRemainExplainedWhileImplicitObjectTypeBecomesExplicit() {
        val source = RemoteToolDefinition("remote_lookup", "Look up an account", """{"properties":{"id":{"type":"string"},"name":{"type":"string"}},"anyOf":[{"required":["id"]},{"required":["name"]}]}""")
        val exported = PhoneToolContracts.forResponses(source)
        val wire = Json.parseToJsonElement(exported.inputSchema).jsonObject
        assertEquals(JsonPrimitive("object"), wire["type"])
        assertNull(wire["anyOf"])
        assertEquals("remote_lookup", exported.name)
        assertTrue(exported.description.startsWith("Look up an account"))
        assertTrue(exported.description.contains("anyOf"))
        assertTrue(exported.description.contains("id"))
        assertTrue(exported.description.contains("name"))
        assertEquals(exported, PhoneToolContracts.forResponses(exported))
    }

    @Test fun incompatibleOrOversizedSchemasAreRejectedWithoutInventingContracts() {
        listOf("[]", """{"type":"array","items":{"type":"string"}}""", buildJsonObject { put("type", "object"); put("description", "x".repeat(33000)) }.toString()).forEach { schema ->
            assertFailsWith<IllegalArgumentException> { PhoneToolContracts.forResponses(RemoteToolDefinition("remote", "Remote tool", schema)) }
        }
    }

    private fun schema(id: String) = Json.parseToJsonElement(assertNotNull(PhoneToolContracts.definition(id), "Missing contract: $id").inputSchema).jsonObject
    private fun required(schema: JsonObject) = schema["required"]?.jsonArray.orEmpty().map { it.jsonPrimitive.content }.toSet()
}
