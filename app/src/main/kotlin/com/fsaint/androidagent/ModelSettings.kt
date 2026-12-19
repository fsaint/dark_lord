package com.fsaint.androidagent

import android.content.Context
import com.fsaint.androidagent.model.PrincipalRole
import com.fsaint.androidagent.policy.Principal
import com.fsaint.androidagent.runtime.DEFAULT_CLAUDE_MODEL
import com.fsaint.androidagent.runtime.DEFAULT_OPENAI_MODEL
import com.fsaint.androidagent.runtime.isValidClaudeModelId
import com.fsaint.androidagent.runtime.isValidOpenAiModelId

enum class ModelProvider(val label: String, val keyHint: String, val defaultModel: String, internal val modelKey: String, val acceptsModel: (String) -> Boolean) {
    OPENAI("OpenAI", "sk-…", DEFAULT_OPENAI_MODEL, "openai_model", { isValidOpenAiModelId(it) && !it.startsWith("claude-") }),
    CLAUDE("Claude", "sk-ant-…", DEFAULT_CLAUDE_MODEL, "claude_model", ::isValidClaudeModelId),
}

/** What the settings screen shows; keys themselves are never read back. */
data class ModelConnection(val provider: ModelProvider = ModelProvider.OPENAI, val models: Map<ModelProvider, String> = emptyMap(), val savedKeys: Set<ModelProvider> = emptySet())

/** Owner-chosen provider and model ids; read on every request so a change applies to the next turn. */
class ModelSettings(context: Context) {
    private val preferences = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun provider(): ModelProvider = ModelProvider.entries.firstOrNull { it.name == preferences.getString(PROVIDER, null) } ?: ModelProvider.OPENAI

    fun setProvider(owner: Principal, provider: ModelProvider): Boolean {
        if (owner.role != PrincipalRole.OWNER) return false
        preferences.edit().putString(PROVIDER, provider.name).apply()
        return true
    }

    fun model(provider: ModelProvider): String = preferences.getString(provider.modelKey, null)?.takeIf(provider.acceptsModel) ?: provider.defaultModel

    fun setModel(owner: Principal, provider: ModelProvider, id: String): Boolean {
        val trimmed = id.trim()
        if (owner.role != PrincipalRole.OWNER || !provider.acceptsModel(trimmed)) return false
        preferences.edit().putString(provider.modelKey, trimmed).apply()
        return true
    }

    private companion object {
        const val FILE = "model_settings"
        const val PROVIDER = "provider"
    }
}
