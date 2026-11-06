package com.fsaint.androidagent.runtime

import com.fsaint.androidagent.mcp.*
import com.fsaint.androidagent.model.*
import com.fsaint.androidagent.policy.RemoteToolDefinition
import kotlinx.serialization.json.*

const val MCP_INVENTORY_TOOL = "mcp_inventory"
const val MCP_SEARCH_TOOL = "tool_search"

data class ConversationToolSnapshot(
    val definitions: Map<String, RemoteToolDefinition> = emptyMap(),
    val inventory: List<String> = emptyList(),
    val refreshDefinitions: (suspend (Int) -> Map<String, RemoteToolDefinition>)? = null,
    val isReadOnly: (String) -> Boolean = { false },
    val execute: suspend (ToolCall) -> ToolResult<Any> = { ToolResult(false, error = ToolError.NOT_FOUND) },
)
interface ConversationToolExtension { suspend fun prepare(session: ScopedAgentSession): ConversationToolSnapshot }

class McpConversationExtension(private val manager: McpConnectionManager) : ConversationToolExtension {
    override suspend fun prepare(session: ScopedAgentSession): ConversationToolSnapshot {
        var catalog = manager.snapshot(session)
        var capacity = 128
        val loaded = linkedMapOf<String, McpBinding>()
        val definitions = linkedMapOf<String, RemoteToolDefinition>()
        val builtins = linkedMapOf(
            MCP_SEARCH_TOOL to RemoteToolDefinition(MCP_SEARCH_TOOL,
                "Required discovery step for external-service tasks when matching tools are not yet loaded. Search all authorized MCP tools by words in the server name, tool name, or purpose; matching tools are loaded for the next turn. Results include purpose and required inputs. Use offset to page matches. Loaded tools persist; if capacity is full, pass aliases in unload to free slots and search again. Empty query browses the catalog. This tool verifies catalog discovery only: it does not execute remote actions or verify account access. To verify access, select a relevant read-only task tool from the loaded results.",
                """{"type":"object","properties":{"query":{"type":"string","description":"Words matching server, tool name, or purpose; empty to browse"},"offset":{"type":"integer","minimum":0},"limit":{"type":"integer","minimum":1,"maximum":20},"unload":{"type":"array","items":{"type":"string"},"description":"Previously loaded aliases to remove from this conversation"}},"required":["query"],"additionalProperties":false}"""),
            MCP_INVENTORY_TOOL to RemoteToolDefinition(MCP_INVENTORY_TOOL,
                "Report MCP connection status and counts only. An empty tools list or zero callableToolCount means no tools are loaded yet, NOT that discovered tools are unavailable. This does not check task capabilities: after this inventory, use tool_search with the user's task keywords to find and load relevant tools before answering whether the task is supported.",
                """{"type":"object","properties":{},"additionalProperties":false}"""),
        )
        fun rebuild() {
            definitions.clear()
            definitions.putAll(builtins.entries.take(capacity).associate { it.toPair() })
            loaded.entries.take((capacity - definitions.size).coerceAtLeast(0)).forEach { (alias, binding) ->
                definitions[alias] = RemoteToolDefinition(alias,
                    "MCP server ${binding.connection.displayName.take(80)} / ${binding.tool.name}: ${binding.tool.description}",
                    binding.tool.inputSchema.toString())
            }
        }
        suspend fun refresh() {
            catalog = manager.snapshot(session, discover = false)
            // Configuration or schema changes invalidate a previously loaded definition.
            loaded.entries.removeAll { (alias, old) -> catalog.tools[alias]?.let { it.connection == old.connection && it.tool == old.tool } != true }
            loaded.keys.toList().forEach { alias -> loaded[alias] = catalog.tools.getValue(alias) }
            rebuild()
        }
        fun arguments(call: ToolCall): JsonObject = call.arguments[MCP_ARGUMENTS_KEY]?.let(::parseMcpObject)
            ?: JsonObject(call.arguments.mapValues { (key, value) ->
                if (key in setOf("offset", "limit", "unload")) Json.parseToJsonElement(value) else JsonPrimitive(value)
            })
        rebuild()
        return ConversationToolSnapshot(
            definitions = definitions,
            inventory = catalog.inventory + "Use tool_search to search and load deferred MCP tools; discovered catalogs are independent of the model tool limit.",
            refreshDefinitions = { available ->
                capacity = available.coerceIn(0, 128)
                refresh()
                definitions.toMap()
            },
            isReadOnly = { name -> name in builtins || loaded[name]?.tool?.readOnly == true },
            execute = { call ->
                when (call.name) {
                    MCP_SEARCH_TOOL -> {
                        refresh()
                        val args = runCatching { arguments(call) }.getOrNull()
                        val query = (args?.get("query") as? JsonPrimitive)?.takeIf { it.isString }?.content
                        val offset = (args?.get("offset") as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull ?: 0
                        val limit = (args?.get("limit") as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull ?: 5
                        val unload = args?.get("unload")
                        val valid = query != null && query.length <= 512 && offset >= 0 && limit in 1..20 &&
                            (unload == null || unload is JsonArray && unload.all { it is JsonPrimitive && it.isString }) &&
                            args?.keys?.all { it in setOf("query", "offset", "limit", "unload") } == true &&
                            (args["offset"] == null || (args["offset"] is JsonPrimitive && !args["offset"]!!.jsonPrimitive.isString && args["offset"]!!.jsonPrimitive.intOrNull != null)) &&
                            (args["limit"] == null || (args["limit"] is JsonPrimitive && !args["limit"]!!.jsonPrimitive.isString && args["limit"]!!.jsonPrimitive.intOrNull != null))
                        if (!valid) ToolResult(false, error = ToolError.FAILED, payload = "Provide query (up to 512 characters), offset >= 0, limit 1..20, and optional unload aliases.")
                        else {
                            (unload as? JsonArray)?.forEach { loaded.remove(it.jsonPrimitive.content) }
                            val terms = query!!.lowercase().split(Regex("\\s+")).filter(String::isNotBlank)
                            val ranked = catalog.tools.entries.map { entry ->
                                val (alias, binding) = entry
                                val text = "$alias ${binding.connection.displayName} ${binding.tool.name} ${binding.tool.description}".lowercase()
                                entry to terms.count(text::contains)
                            }
                            val exact = ranked.filter { it.second == terms.size }
                            val matches = (exact.ifEmpty { ranked.filter { it.second > 0 } })
                                .sortedWith(compareByDescending<Pair<Map.Entry<String, McpBinding>, Int>> { it.second }.thenBy { it.first.key })
                                .map { it.first }
                            val page = matches.drop(offset).take(limit)
                            val slots = (capacity - builtins.size).coerceAtLeast(0)
                            page.forEach { (alias, binding) -> if (alias in loaded || loaded.size < slots) loaded[alias] = binding }
                            rebuild()
                            ToolResult(true, payload = buildJsonObject {
                                put("verificationScope", "catalog_only")
                                put("remoteExecutionPerformed", false)
                                put("notice", "Search succeeded in the local tool catalog only. No remote account tool was executed and account access remains unverified. Use a suitable read-only task tool next if the user requested access verification; otherwise report discovered tools only.")
                                put("totalMatches", matches.size)
                                put("matches", buildJsonArray { page.forEach { (alias, binding) -> add(buildJsonObject {
                                    put("alias", alias); put("name", binding.tool.name)
                                    put("serverName", binding.connection.displayName.take(80)); put("description", binding.tool.description)
                                    put("required", binding.tool.inputSchema["required"] ?: JsonArray(emptyList()))
                                    put("inputSchema", binding.tool.inputSchema)
                                    put("loaded", alias in definitions)
                                }) } })
                                if (offset.toLong() + page.size < matches.size) put("nextOffset", offset + page.size)
                                put("availableSlots", (slots - loaded.size).coerceAtLeast(0))
                                put("message", if (page.any { it.key !in definitions }) "Capacity full. Pass loaded aliases in unload to free slots, then search again." else "Loaded matches can be called on the next model turn.")
                            }, verification = VerificationState.VERIFIED)
                        }
                    }
                    MCP_INVENTORY_TOOL -> {
                        refresh()
                        ToolResult(true, payload = buildJsonObject {
                            put("verificationScope", "catalog_only")
                            put("remoteExecutionPerformed", false)
                            put("servers", buildJsonArray { catalog.servers.forEach { server -> add(buildJsonObject {
                                put("id", server.id); put("name", server.name); put("status", server.status)
                                put("toolCount", server.toolCount); put("message", server.message)
                            }) } })
                            put("discoveredToolCount", catalog.tools.size)
                            val callableCount = definitions.keys.count { it !in builtins }
                            put("callableToolCount", callableCount)
                            val deferredCount = (catalog.tools.size - callableCount).coerceAtLeast(0)
                            put("deferredToolCount", deferredCount)
                            if (deferredCount > 0) put("nextTool", MCP_SEARCH_TOOL)
                            put("tools", buildJsonArray { loaded.filterKeys { it in definitions }.forEach { (alias, binding) -> add(buildJsonObject {
                                put("serverId", binding.connection.id); put("name", binding.tool.name); put("alias", alias)
                                put("callable", true)
                            }) } })
                            put("notes", buildJsonArray {
                                add("The tools list contains loaded tools only. Zero callableToolCount is not evidence that a task is unsupported. When discovered tools exist, call tool_search with task keywords (for email: mail, email, account), then use a matching read-only task tool before claiming access or denying availability. Loaded tools remain until explicitly unloaded or authorization/configuration changes.")
                                catalog.inventory.forEach { add(it) }
                            })
                        }, verification = VerificationState.VERIFIED)
                    }
                    else -> if (call.name !in definitions || call.name !in loaded) ToolResult(false, error = ToolError.NOT_FOUND)
                        else manager.execute(session, McpSnapshot(loaded.toMap(), emptyList()), call)
                }
            },
        )
    }
}
