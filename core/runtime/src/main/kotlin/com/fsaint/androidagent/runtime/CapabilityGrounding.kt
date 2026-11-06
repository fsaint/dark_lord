package com.fsaint.androidagent.runtime

import com.fsaint.androidagent.model.VerificationState

/** Bounded guards for common unsupported access claims, not a general semantic verifier. */
internal object CapabilityGrounding {
    private val denial = Regex(
        """\b(?:i|we)\s+(?:can't|cannot|can not|don't|do not|am unable to|are unable to)\s+(?:[a-z]+\s+){0,6}(?:access|read|use|connect|retrieve|browse|interact|send|share|deliver|forward)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val unavailableTools = Regex(
        """\b(?:no|zero)\s+(?:(?:currently|callable|available|matching|connected)\s+)*tools?\s+(?:are\s+)?(?:available\b|for\b|to\b)""",
        RegexOption.IGNORE_CASE,
    )
    private fun deniesCapability(text: String): Boolean =
        denial.containsMatchIn(text.replace('’', '\'')) || unavailableTools.containsMatchIn(text)

    fun unverifiedDenial(text: String, transcript: ConversationTranscript): Boolean =
        deniesCapability(text) && transcript.turns
            .filterIsInstance<ConversationTurn.ToolOutput>().none { it.call.name != MCP_INVENTORY_TOOL }

    private val verifiedAccess = Regex(
        """\b(?:access(?:\s+to\s+(?:your|the)\s+[\p{L}\p{N}_ -]{1,60})?|(?:your|the)\s+[\p{L}\p{N}_ -]{1,60}\s+access)\s+(?:has\s+been|is|was)\s+(?:successfully\s+)?(?:verified|confirmed)\b|\b(?:i|we)\s+(?:have\s+)?(?:verified|confirmed)\s+(?:your\s+)?access\b""",
        RegexOption.IGNORE_CASE,
    )
    fun unverifiedAccessClaim(text: String, transcript: ConversationTranscript): Boolean =
        verifiedAccess.containsMatchIn(text) && transcript.turns.filterIsInstance<ConversationTurn.ToolOutput>().none {
            it.call.name !in setOf(MCP_SEARCH_TOOL, MCP_INVENTORY_TOOL) &&
                it.result.success && it.result.verification == VerificationState.VERIFIED
        }

    // During the single corrective pass, omit historical unsupported access-claim prose from model
    // context only. Keep user constraints, tool outcomes, and the stored chat unchanged.
    fun correctionHistory(messages: List<PriorMessage>): List<PriorMessage> = messages.filterNot {
        it.role == "assistant" && (deniesCapability(it.text) || verifiedAccess.containsMatchIn(it.text) || it.text == UNVERIFIED)
    }

    const val CORRECTION = """The preceding draft made an access claim without sufficient task evidence. A successful tool_search or mcp_inventory verifies only catalog discovery, never account access. To verify access, select a relevant read-only task/account/status tool and inspect its successful verified result. If the server has no suitable read-only probe, or the user disallows the available operation, say access remains unverified and explain that specific limitation. Do not claim that discovery or loaded tools verified an account. If tool_search is advertised and the task tool is not loaded, call tool_search with task keywords next (for email, try mail or account), then use a matching read-only task tool. Inventory alone is not a task capability check: positive discoveredToolCount with zero callableToolCount means deferred tools await loading, not that no tools are available. Re-evaluate the current authorized capability catalog and inventory, not earlier assistant denials. Use a relevant read-only discovery/account/status tool to check access before answering. Tool availability is not proof that an account is authorized. If the user requests an action, use the appropriate tool after resolving required identifiers; do not merely describe the tool. Do not perform writes just to test capability, repeat completed effects, or invent access results. If there is no matching capability, explain that specific missing capability rather than a generic model limitation."""
    const val UNVERIFIED = "I can see tools available for this session, but I haven't verified access for that request. No successful task execution was verified."
}
