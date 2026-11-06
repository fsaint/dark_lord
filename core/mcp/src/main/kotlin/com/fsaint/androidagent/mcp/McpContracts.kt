package com.fsaint.androidagent.mcp

import com.fsaint.androidagent.model.ToolError

data class McpConnection(
    val id: String,
    val displayName: String,
    val endpoint: String,
    val tools: List<McpToolDescriptor> = emptyList(),
)

data class McpToolDescriptor(val name: String, val description: String)
/** Reads the existing endpoint/NUL/OAuth-fields format without rewriting saved settings. */
fun decodeMcpConfiguration(id: String, name: String, bytes: ByteArray): McpConnection =
    McpConnection(id, name, bytes.toString(Charsets.UTF_8).substringBefore('\u0000').trim())
