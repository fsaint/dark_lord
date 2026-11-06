package com.fsaint.androidagent

import android.content.Context
import com.fsaint.androidagent.model.PrincipalRole
import com.fsaint.androidagent.policy.Principal
import com.fsaint.androidagent.runtime.DEFAULT_OPENAI_MODEL
import com.fsaint.androidagent.runtime.isValidOpenAiModelId

/** Owner-chosen OpenAI model id; read on every request so a change applies to the next turn. */
class ModelSettings(context: Context) {
    private val preferences = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun model(): String = preferences.getString(KEY, null)?.takeIf(::isValidOpenAiModelId) ?: DEFAULT_OPENAI_MODEL

    fun setModel(owner: Principal, id: String): Boolean {
        val trimmed = id.trim()
        if (owner.role != PrincipalRole.OWNER || !isValidOpenAiModelId(trimmed)) return false
        preferences.edit().putString(KEY, trimmed).apply()
        return true
    }

    private companion object {
        const val FILE = "model_settings"
        const val KEY = "openai_model"
    }
}
