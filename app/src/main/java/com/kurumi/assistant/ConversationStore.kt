package com.kurumi.assistant

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

data class ConversationTurn(
    val role: String,
    val content: String,
)

/**
 * Small on-device conversation history shared by the foreground UI and voice service.
 * Only the last 24 user/assistant turns are retained; API keys and images are never stored here.
 */
object ConversationStore {
    private const val PREFS = "kurumi_conversation"
    private const val KEY_TURNS = "turns"
    private const val MAX_TURNS = 24
    private const val MAX_MESSAGE_CHARS = 5000

    @Synchronized
    fun read(context: Context): List<ConversationTurn> {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_TURNS, null) ?: return emptyList()
        return try {
            val array = JSONArray(raw)
            buildList {
                for (index in 0 until array.length()) {
                    val item = array.optJSONObject(index) ?: continue
                    val role = item.optString("role")
                    val text = item.optString("content")
                    if ((role == "user" || role == "assistant") && text.isNotBlank()) {
                        add(ConversationTurn(role, text.take(MAX_MESSAGE_CHARS)))
                    }
                }
            }.takeLast(MAX_TURNS)
        } catch (_: Exception) {
            emptyList()
        }
    }

    @Synchronized
    fun append(context: Context, role: String, content: String): List<ConversationTurn> {
        require(role == "user" || role == "assistant")
        val safeContent = content.trim().take(MAX_MESSAGE_CHARS)
        if (safeContent.isBlank()) return read(context)
        val updated = (read(context) + ConversationTurn(role, safeContent)).takeLast(MAX_TURNS)
        val array = JSONArray()
        updated.forEach { turn ->
            array.put(JSONObject().put("role", turn.role).put("content", turn.content))
        }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY_TURNS, array.toString()).apply()
        return updated
    }

    @Synchronized
    fun clear(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().remove(KEY_TURNS).apply()
    }
}
