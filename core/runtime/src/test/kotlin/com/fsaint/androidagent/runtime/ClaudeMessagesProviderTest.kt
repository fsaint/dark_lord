package com.fsaint.androidagent.runtime

import com.fsaint.androidagent.model.AgentEvent
import com.fsaint.androidagent.model.PrincipalRole
import com.fsaint.androidagent.model.ToolCall
import com.fsaint.androidagent.model.ToolError
import com.fsaint.androidagent.model.ToolResult
import com.fsaint.androidagent.policy.AgentContext
import com.fsaint.androidagent.policy.Principal
import com.fsaint.androidagent.policy.RemoteToolDefinition
import com.fsaint.androidagent.policy.ScopeRegistry
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import org.junit.jupiter.api.Test
import kotlin.test.*

class ClaudeMessagesProviderTest {
    private val owner = Principal("owner", null, PrincipalRole.OWNER)
    private val event = AgentEvent("sms:1", "sms.received", "+15550100", 1, emptyMap())
    private val sent = mutableListOf<OpenAiHttpRequest>()
    private fun request(text: String = "hi", channel: String = "SMS", context: AgentContext = AgentContext(setOf("device.battery"), emptyMap())) =
        ConversationRequest(ScopeRegistry().sessionFor(owner, channel), event, context, text)
    private fun client(model: String = DEFAULT_CLAUDE_MODEL, key: String = "sk-ant-test", respond: (Int) -> OpenAiHttpResponse) =
        ClaudeHttpClient(object : OpenAiHttpTransport {
            override suspend fun execute(request: OpenAiHttpRequest): OpenAiHttpResponse { sent += request; return respond(sent.size) }
        }, object : OpenAiApiKeyProvider { override suspend fun apiKey() = key }, model = { model })
    private fun reply(content: String, stop: String = "end_turn") = OpenAiHttpResponse(200, """{"content":$content,"stop_reason":"$stop"}""")
    private val ok = reply("""[{"type":"text","text":"Hello."}]""")
    private fun body(index: Int = sent.lastIndex) = Json.parseToJsonElement(sent[index].body).jsonObject
    private fun JsonObject.text(key: String) = getValue(key).jsonPrimitive.content

    @Test fun keyGoesOnlyInClaudesHeaderAndToClaudesServer() = runTest {
        assertEquals(ConversationResponse.Final("Hello."), client { ok }.respond(request()))
        val http = sent.single()
        assertEquals("https://api.anthropic.com/v1/messages", http.url)
        assertEquals("", http.authorization)
        assertEquals("sk-ant-test", http.headers["x-api-key"])
        assertEquals("2026-10-21", http.headers["anthropic-version"])
        assertFalse("sk-ant" in http.body)
        assertEquals("claude-opus-5-5", body().text("model"))
        assertTrue("SMS text message" in body().text("system"))
    }

    @Test fun everyPhoneToolIsOfferedWithASchemaClaudeAccepts() = runTest {
        val remote = RemoteToolDefinition("mcp_conditional", "Lookup", """{"type":"object","properties":{"id":{"type":"integer"}},"anyOf":[{"required":["id"]}]}""")
        client { ok }.respond(request(context = AgentContext(PhoneToolContracts.ids, emptyMap(), remoteTools = mapOf(remote.name to remote))))
        val tools = body().getValue("tools").jsonArray.map { it.jsonObject }
        assertEquals(PhoneToolContracts.ids.size + 1, tools.size)
        tools.forEach {
            assertTrue(Regex("^[a-zA-Z0-9_-]{1,128}$").matches(it.text("name")))
            val schema = it.getValue("input_schema").jsonObject
            assertEquals("object", schema.text("type"))
            assertTrue(schema.keys.intersect(setOf("anyOf", "allOf", "oneOf")).isEmpty())
        }
    }

    @Test fun toolRoundTripReturnsClaudesReasoningUnchanged() = runTest {
        val content = """[{"type":"thinking","thinking":"","signature":"abc=="},{"type":"tool_use","id":"toolu_1","name":"device_battery","input":{}}]"""
        val call = assertIs<ConversationResponse.Tool>(client { reply(content, "tool_use") }.respond(request()))
        assertEquals(ToolCall("device.battery"), call.call)
        val transcript = ConversationTranscript(listOf(
            ConversationTurn.AssistantTool(call.call, call.callId, call.argumentsJson, call.claudeContent),
            ConversationTurn.ToolOutput(call.call, ToolResult(false, error = ToolError.FAILED), call.callId)), 1)
        client { ok }.respond(request().copy(transcript = transcript))
        val (question, assistant, result) = body().getValue("messages").jsonArray.map { it.jsonObject }
        assertEquals("user", question.text("role"))
        assertEquals(Json.parseToJsonElement(content), assistant["content"])
        val block = result.getValue("content").jsonArray.single().jsonObject
        assertEquals("toolu_1", block.text("tool_use_id"))
        assertEquals("true", block.text("is_error"))
    }

    @Test fun harnessRunsAToolAndAnswersThroughClaude() = runTest {
        val content = """[{"type":"thinking","thinking":"","signature":"s"},{"type":"tool_use","id":"toolu_1","name":"device_battery","input":{}}]"""
        val router = com.fsaint.androidagent.policy.ScopedToolRouter(mapOf("device.battery" to { _ -> ToolResult(true, payload = 81) }), ScopeRegistry())
        val result = ConversationHarness(client { if (it == 1) reply(content, "tool_use") else reply("""[{"type":"text","text":"81%"}]""") }, router).run(request("battery?"))
        assertEquals("81%", result.response)
        val messages = body().getValue("messages").jsonArray
        assertEquals(Json.parseToJsonElement(content), messages[1].jsonObject["content"])
        assertTrue("81" in messages[2].toString())
    }

    @Test fun aCallOpenAiMadeEarlierIsRebuiltForClaude() = runTest {
        val call = ToolCall("browser.search", mapOf("query" to "ramen"))
        client { ok }.respond(request().copy(transcript = ConversationTranscript(listOf(
            ConversationTurn.AssistantTool(call, "call_9", """{"query":"ramen"}"""), ConversationTurn.ToolOutput(call, ToolResult(true, payload = "x"), "call_9")), 1)))
        val use = body().getValue("messages").jsonArray[1].jsonObject.getValue("content").jsonArray.single().jsonObject
        assertEquals("tool_use", use.text("type")); assertEquals("call_9", use.text("id")); assertEquals("browser_search", use.text("name"))
        assertEquals("ramen", use.getValue("input").jsonObject.text("query"))
    }

    @Test fun photosAndHistoryStartWithTheUser() = runTest {
        client { ok }.respond(request().copy(image = ConversationImage("image/jpeg", byteArrayOf(1, 2), "New photo"),
            priorMessages = listOf(PriorMessage("assistant", "Earlier reply"), PriorMessage("user", " "))))
        val messages = body().getValue("messages").jsonArray.map { it.jsonObject }
        assertEquals(listOf("user", "assistant", "user"), messages.map { it.text("role") })
        val source = messages.last().getValue("content").jsonArray.last().jsonObject.getValue("source").jsonObject
        assertEquals("image/jpeg", source.text("media_type")); assertEquals("AQI=", source.text("data"))
    }

    @Test fun spokenTurnsThinkLessAndOldModelsAreNotSentNewSettings() = runTest {
        client { ok }.respond(request(channel = "VOICE"))
        assertEquals("low", body().getValue("output_config").jsonObject.text("effort"))
        client("claude-haiku-4-5") { ok }.respond(request())
        assertTrue(body().keys.intersect(setOf("thinking", "output_config", "fallbacks")).isEmpty())
        assertNull(sent.last().headers["anthropic-beta"])
        client("claude-haiku-5-5") { ok }.respond(request())
        assertTrue("thinking" in body()); assertFalse("fallbacks" in body())
        assertFalse("temperature" in body())
    }

    @Test fun finalSummaryMayNotCallTools() = runTest {
        client { ok }.respond(request().copy(allowTools = false))
        assertEquals("none", body().getValue("tool_choice").jsonObject.text("type"))
    }

    @Test fun aDeclinedOrCutOffReplyNeverRunsATool() = runTest {
        val half = """[{"type":"tool_use","id":"t","name":"sms_reply","input":{}}]"""
        assertEquals(ConversationResponse.Final("Claude declined to help with that request."), client { reply(half, "refusal") }.respond(request()))
        assertFailsWith<OpenAiProviderException> { client { reply(half, "max_tokens") }.respond(request()) }
        assertFailsWith<OpenAiProviderException> { client { OpenAiHttpResponse(200, "<html>") }.respond(request()) }
    }

    @Test fun overloadIsRetriedButAnEmptyBalanceIsNot() = runTest {
        assertEquals(ConversationResponse.Final("Hello."), client { if (it < 3) OpenAiHttpResponse(529, "{}") else ok }.respond(request()))
        assertEquals(4_000, currentTime)
        sent.clear()
        val broke = assertFailsWith<OpenAiProviderException> { client { OpenAiHttpResponse(402, """{"error":{"type":"billing_error"}}""") }.respond(request()) }
        assertEquals(1, sent.size)
        assertEquals("Claude says the account is out of credits. Add billing at platform.claude.com, then try again.", plainModelFailure(broke))
        sent.clear()
        assertFailsWith<OpenAiProviderException> { client { OpenAiHttpResponse(429, "{}", retryAfterSeconds = 600) }.respond(request()) }
        assertEquals(1, sent.size)
    }

    @Test fun unknownModelIsNamed() = runTest {
        val error = assertFailsWith<OpenAiProviderException> {
            client("claude-nope") { OpenAiHttpResponse(404, """{"type":"error","error":{"type":"not_found_error","message":"model: claude-nope"}}""") }.respond(request())
        }
        assertEquals("model claude-nope unavailable", error.detail)
    }

    @Test fun eachKeyStoreRefusesTheOtherProvidersKey() = runTest {
        class Memory : OpenAiSecretStore { var value: String? = null
            override suspend fun read() = value; override suspend fun write(value: String) { this.value = value }; override suspend fun clear() { value = null } }
        val openAi = OwnerOnlyOpenAiCredentialStore(Memory())
        val claude = OwnerOnlyOpenAiCredentialStore(Memory()) { it.startsWith(CLAUDE_KEY_PREFIX) }
        assertEquals(CredentialOutcome.DENIED, openAi.set(owner, "sk-ant-abc"))
        assertEquals(CredentialOutcome.DENIED, claude.set(owner, "sk-proj-abc"))
        assertFalse(claude.hasKey())
        assertEquals(CredentialOutcome.SAVED, claude.set(owner, " sk-ant-abc\n"))
        assertTrue(claude.hasKey())
        sent.clear()
        assertFailsWith<OpenAiProviderException> { client(key = "sk-proj-abc") { ok }.respond(request()) }
        assertTrue(sent.isEmpty())
    }

    @Test fun theOtherProviderAnswersWhenTheChosenOneCannot() = runTest {
        fun failing(name: String) = object : ConversationModel {
            override suspend fun respond(request: ConversationRequest) = throw OpenAiProviderException(ToolError.NETWORK_ERROR, "HTTP 402: {}", name)
        }
        val answering = object : ConversationModel { override suspend fun respond(request: ConversationRequest) = ConversationResponse.Final("ok") }
        val skipped = mutableListOf<String>()
        assertEquals(ConversationResponse.Final("ok"), FallbackConversationModel({ skipped += it.provider }) { listOf(failing("Claude"), answering) }.respond(request()))
        assertEquals(listOf("Claude"), skipped)
        val both = assertFailsWith<OpenAiProviderException> { FallbackConversationModel { listOf(failing("Claude"), failing("OpenAI")) }.respond(request()) }
        assertEquals("Claude", both.provider)
        val none = assertFailsWith<OpenAiProviderException> { FallbackConversationModel { listOf(ClaudeHttpClient(object : OpenAiHttpTransport {
            override suspend fun execute(request: OpenAiHttpRequest) = error("must not send")
        }, object : OpenAiApiKeyProvider { override suspend fun apiKey(): String = error("none") })) }.respond(request()) }
        assertEquals("No Claude API key is saved. Add one in Settings, then try again.", plainModelFailure(none))
    }
}
