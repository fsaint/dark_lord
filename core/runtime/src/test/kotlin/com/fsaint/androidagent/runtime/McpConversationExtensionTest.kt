package com.fsaint.androidagent.runtime

import com.fsaint.androidagent.mcp.*
import com.fsaint.androidagent.model.*
import com.fsaint.androidagent.policy.*
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import org.junit.jupiter.api.Test
import kotlin.test.*

class McpConversationExtensionTest {
    private val scopes = ScopeRegistry()
    private val owner = scopes.sessionFor(Principal("owner", null, PrincipalRole.OWNER), "LOCAL_API")
    private val guest = scopes.sessionFor(Principal("guest", null, PrincipalRole.UNKNOWN), "SMS")
    private var configs = listOf(McpConnection("one", "Mail", "https://one.test"), McpConnection("two", "Archive", "https://two.test"))
    private val wire = ExtensionWire()
    private val manager = McpConnectionManager({ configs }, scopes, LiveMcpClient(wire))

    @Test fun offlineServersAreDiscoveredOnceInsteadOfBlockingEveryModelTurn() = runTest {
        var requests = 0
        val offline = object : McpStreamTransport {
            override suspend fun exchange(request: McpExchangeRequest, onMessage: suspend (JsonObject) -> Boolean): McpStreamResponse {
                requests++
                return McpStreamResponse(503)
            }
        }
        val manager = McpConnectionManager({ configs }, scopes, LiveMcpClient(offline))
        val snapshot = McpConversationExtension(manager).prepare(owner)
        assertEquals(2, requests)
        repeat(4) { snapshot.refreshDefinitions!!.invoke(128) }
        val search = snapshot.execute(ToolCall(MCP_SEARCH_TOOL, mapOf("query" to "")))
        assertTrue(search.success)
        assertEquals(0, Json.parseToJsonElement(search.payload.toString()).jsonObject["totalMatches"]!!.jsonPrimitive.int)
        val inventory = snapshot.execute(ToolCall(MCP_INVENTORY_TOOL))
        assertTrue(inventory.success)
        assertTrue(inventory.payload.toString().contains("UNREACHABLE"))
        assertEquals(2, requests)
    }

    @Test fun loadedCatalogSurvivesDiscoveryTtlButChangedConfigurationFailsClosedWithoutNetwork() = runTest {
        var now = 0L
        val manager = McpConnectionManager({ configs }, scopes, LiveMcpClient(wire), clock = { now })
        val snapshot = McpConversationExtension(manager).prepare(owner)
        snapshot.execute(ToolCall(MCP_SEARCH_TOOL, mapOf("query" to "Archive tool99")))
        val alias = snapshot.definitions.keys.single { it.startsWith("mcp_") && it != MCP_INVENTORY_TOOL }
        val initialRequests = wire.requestCount
        now = 600_000
        assertTrue(alias in snapshot.refreshDefinitions!!.invoke(128))
        assertEquals(initialRequests, wire.requestCount)
        configs = configs.map { if (it.id == "two") it.copy(endpoint = "https://changed.test") else it }
        assertFalse(alias in snapshot.refreshDefinitions.invoke(128))
        assertFalse(snapshot.execute(ToolCall(alias, mapOf(MCP_ARGUMENTS_KEY to "{}"))).success)
        assertEquals(initialRequests, wire.requestCount)
    }

    @Test fun searchLoadsLateToolsAndReportsTheirPurposeAndRequiredInputs() = runTest {
        val snapshot = McpConversationExtension(manager).prepare(owner)
        assertTrue("tool_search" in snapshot.definitions)
        val result = snapshot.execute(ToolCall("tool_search", mapOf("query" to "Archive tool99")))
        assertTrue(result.success)
        val searchPayload = Json.parseToJsonElement(result.payload.toString()).jsonObject
        assertEquals("catalog_only", searchPayload.getValue("verificationScope").jsonPrimitive.content)
        assertFalse(searchPayload.getValue("remoteExecutionPerformed").jsonPrimitive.boolean)
        val matches = searchPayload["matches"]!!.jsonArray
        assertEquals(1, matches.size)
        val match = matches.single().jsonObject
        assertEquals("tool99", match["name"]!!.jsonPrimitive.content)
        assertEquals("Purpose 99", match["description"]!!.jsonPrimitive.content)
        assertEquals(JsonArray(listOf(JsonPrimitive("query"))), match["required"])
        val alias = match["alias"]!!.jsonPrimitive.content
        assertTrue(alias in snapshot.definitions)
        assertTrue(snapshot.execute(ToolCall(alias, mapOf(MCP_ARGUMENTS_KEY to "{\"query\":\"receipt\"}"))).success)
        assertEquals("https://two.test", wire.calledEndpoint)
    }
    @Test fun capacityRequiresExplicitUnloadAndDoesNotForgetLoadedTools() = runTest {
        val snapshot = McpConversationExtension(manager).prepare(owner)
        assertEquals(2, snapshot.refreshDefinitions!!.invoke(3).size)
        fun search(query: String, unload: String? = null) = ToolCall("tool_search", buildMap {
            put("query", query)
            unload?.let { put("unload", JsonArray(listOf(JsonPrimitive(it))).toString()) }
        })
        val first = snapshot.execute(search("Mail tool99")).payload.toString().let { Json.parseToJsonElement(it).jsonObject }
        val firstAlias = first["matches"]!!.jsonArray.single().jsonObject["alias"]!!.jsonPrimitive.content
        assertEquals(3, snapshot.refreshDefinitions.invoke(3).size)
        val second = snapshot.execute(search("Archive tool99")).payload.toString().let { Json.parseToJsonElement(it).jsonObject }
        val secondMatch = second["matches"]!!.jsonArray.single().jsonObject
        val secondAlias = secondMatch["alias"]!!.jsonPrimitive.content
        assertFalse(secondMatch["loaded"]!!.jsonPrimitive.boolean)
        assertTrue(firstAlias in snapshot.refreshDefinitions.invoke(3))
        assertFalse(snapshot.execute(ToolCall(secondAlias, mapOf(MCP_ARGUMENTS_KEY to "{}"))).success)
        snapshot.execute(search("Archive tool99", firstAlias))
        val active = snapshot.refreshDefinitions.invoke(3)
        assertEquals(3, active.size)
        assertTrue(secondAlias in active)
        assertFalse(firstAlias in active)
    }

    @Test fun pagedSearchCoversEveryDiscoveredToolWithoutExceedingCapacity() = runTest {
        val snapshot = McpConversationExtension(manager).prepare(owner)
        snapshot.refreshDefinitions!!.invoke(4)
        val names = mutableSetOf<String>()
        var offset = 0
        while (true) {
            val result = snapshot.execute(ToolCall("tool_search", mapOf("query" to "", "offset" to offset.toString(), "limit" to "20")))
            val body = Json.parseToJsonElement(result.payload.toString()).jsonObject
            body["matches"]!!.jsonArray.forEach { names += it.jsonObject["alias"]!!.jsonPrimitive.content }
            assertTrue(snapshot.refreshDefinitions.invoke(4).size <= 4)
            offset = body["nextOffset"]?.jsonPrimitive?.int ?: break
        }
        assertEquals(200, names.size)
        val inventory = snapshot.execute(ToolCall(MCP_INVENTORY_TOOL)).payload.toString().let { Json.parseToJsonElement(it).jsonObject }
        assertEquals(200, inventory["discoveredToolCount"]!!.jsonPrimitive.int)
        assertEquals(2, inventory["callableToolCount"]!!.jsonPrimitive.int)
    }

    @Test fun unauthorizedSearchAndRemovedConfigurationNeverLeakOrExecute() = runTest {
        val restricted = McpConversationExtension(manager).prepare(guest)
        val search = restricted.execute(ToolCall("tool_search", mapOf("query" to "")))
        assertEquals(0, Json.parseToJsonElement(search.payload.toString()).jsonObject["totalMatches"]!!.jsonPrimitive.int)
        assertFalse(search.payload.toString().contains("Mail"))
        val snapshot = McpConversationExtension(manager).prepare(owner)
        val loaded = snapshot.execute(ToolCall("tool_search", mapOf("query" to "Archive tool99")))
        val alias = Json.parseToJsonElement(loaded.payload.toString()).jsonObject["matches"]!!.jsonArray.single().jsonObject["alias"]!!.jsonPrimitive.content
        configs = configs.filter { it.id != "two" }
        assertFalse(snapshot.execute(ToolCall(alias, mapOf(MCP_ARGUMENTS_KEY to "{}"))).success)
        assertNull(wire.calledEndpoint)
        assertFalse(alias in snapshot.refreshDefinitions!!.invoke(128))
        val current = snapshot.execute(ToolCall(MCP_INVENTORY_TOOL)).payload.toString()
        assertFalse(current.contains("Archive"))
    }

    @Test fun naturalLanguageSearchRanksRelevantKeywordsWhenSomeWordsDoNotMatch() = runTest {
        val snapshot = McpConversationExtension(manager).prepare(owner)
        val result = snapshot.execute(ToolCall(MCP_SEARCH_TOOL, mapOf("query" to "please find Archive tool99", "limit" to "1")))
        val matches = Json.parseToJsonElement(result.payload.toString()).jsonObject["matches"]!!.jsonArray
        assertEquals(1, matches.size)
        assertEquals("tool99", matches.single().jsonObject["name"]!!.jsonPrimitive.content)
        assertEquals("Archive", matches.single().jsonObject["serverName"]!!.jsonPrimitive.content)
    }

    @Test fun searchUsesNativeJsonArgumentsAndRejectsMalformedPagination() = runTest {
        val snapshot = McpConversationExtension(manager).prepare(owner)
        val result = snapshot.execute(ToolCall(MCP_SEARCH_TOOL, mapOf(MCP_ARGUMENTS_KEY to """{"query":"Archive tool99","limit":1}""")))
        assertTrue(result.success)
        assertEquals(1, Json.parseToJsonElement(result.payload.toString()).jsonObject["matches"]!!.jsonArray.size)
        for (args in listOf("""{"query":"","offset":-1}""", """{"query":"","limit":21}""", """{"query":"","offset":"2"}""", """{"query":"","unload":false}""", """{"query":"","limit":{}}""")) {
            assertFalse(snapshot.execute(ToolCall(MCP_SEARCH_TOOL, mapOf(MCP_ARGUMENTS_KEY to args))).success, args)
        }
    }

    @Test fun explicitlyGrantedServerDoesNotExposeOtherCatalogs() = runTest {
        scopes.grant(guest.principalId, ResourceType.MCP, "one")
        val snapshot = McpConversationExtension(manager).prepare(guest)
        val result = snapshot.execute(ToolCall(MCP_SEARCH_TOOL, mapOf("query" to "")))
        val body = Json.parseToJsonElement(result.payload.toString()).jsonObject
        assertEquals(100, body["totalMatches"]!!.jsonPrimitive.int)
        assertFalse(body.toString().contains("Archive"))
        assertFalse(snapshot.execute(ToolCall(MCP_INVENTORY_TOOL)).payload.toString().contains("Archive"))
    }

    @Test fun readOnlyMetadataRequiresAnExplicitServerHint() = runTest {
        val snapshot = McpConversationExtension(manager).prepare(owner)
        snapshot.execute(ToolCall("tool_search", mapOf("query" to "Mail tool99")))
        val alias = snapshot.definitions.keys.single { it.startsWith("mcp_") && it != MCP_INVENTORY_TOOL }
        assertTrue(snapshot.isReadOnly(MCP_SEARCH_TOOL))
        assertTrue(snapshot.isReadOnly(MCP_INVENTORY_TOOL))
        assertTrue(snapshot.isReadOnly(alias))
        snapshot.execute(ToolCall("tool_search", mapOf("query" to "Mail tool98")))
        val unannotated = snapshot.definitions.keys.single { it.startsWith("mcp_") && it != MCP_INVENTORY_TOOL && it != alias }
        assertFalse(snapshot.isReadOnly(unannotated))
    }

}

private class ExtensionWire : McpStreamTransport {
    var calledEndpoint: String? = null
    var requestCount = 0
    override suspend fun exchange(request: McpExchangeRequest, onMessage: suspend (JsonObject) -> Boolean): McpStreamResponse {
        requestCount++
        val method = request.body["method"]!!.jsonPrimitive.content
        if (method.startsWith("notifications/")) return McpStreamResponse(202)
        val result = when (method) {
            "initialize" -> Json.parseToJsonElement("""{"protocolVersion":"2025-06-18","capabilities":{"tools":{}}}""").jsonObject
            "tools/list" -> buildJsonObject { put("tools", buildJsonArray { repeat(100) { index -> add(buildJsonObject {
                put("name", "tool$index"); put("description", "Purpose $index")
                if (index == 99) put("annotations", buildJsonObject { put("readOnlyHint", true) })
                put("inputSchema", Json.parseToJsonElement("""{"type":"object","properties":{"query":{"type":"string"}},"required":["query"]}"""))
            }) } }) }
            "tools/call" -> {
                calledEndpoint = request.url
                buildJsonObject { put("content", buildJsonArray { add(buildJsonObject { put("type", "text"); put("text", "Found receipt") }) }) }
            }
            else -> error("Unexpected method $method")
        }
        onMessage(buildJsonObject { put("jsonrpc", "2.0"); put("id", request.body["id"]!!); put("result", result) })
        return McpStreamResponse(200)
    }
}
