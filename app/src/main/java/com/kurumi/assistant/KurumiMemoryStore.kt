package com.kurumi.assistant

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Lightweight local conversational state. It stores short, user-authored preferences
 * only when the wording clearly signals a preference or a request to remember.
 * Mood is a temporary tone hint, not a diagnosis or a claim about the user's feelings.
 */
object KurumiMemoryStore {
    private const val PREFS = "kurumi_adaptive_memory"
    private const val KEY_MOOD = "mood"
    private const val KEY_INTERACTIONS = "interactions"
    private const val KEY_LAST_ACTIVE = "last_active"
    private const val KEY_MEMORIES = "memories"
    private const val MAX_MEMORIES = 12
    private const val MAX_MEMORY_CHARS = 180

    @Synchronized
    fun observeUserMessage(context: Context, message: String) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val normalized = message.lowercase(Locale.ROOT)
        val mood = detectTone(normalized)
        val now = System.currentTimeMillis()
        val editor = prefs.edit()
            .putString(KEY_MOOD, mood)
            .putInt(KEY_INTERACTIONS, (prefs.getInt(KEY_INTERACTIONS, 0) + 1).coerceAtMost(10000))
            .putLong(KEY_LAST_ACTIVE, now)

        val memoryCandidate = extractExplicitPreference(message)
        if (memoryCandidate != null) {
            val memories = readMemories(prefs.getString(KEY_MEMORIES, null)).toMutableList()
            if (memories.none { it.equals(memoryCandidate, ignoreCase = true) }) {
                memories.add(memoryCandidate)
                while (memories.size > MAX_MEMORIES) memories.removeAt(0)
                val array = JSONArray()
                memories.forEach(array::put)
                editor.putString(KEY_MEMORIES, array.toString())
            }
        }
        editor.apply()
    }

    fun promptContext(context: Context): String {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val mood = prefs.getString(KEY_MOOD, "neutro") ?: "neutro"
        val interactions = prefs.getInt(KEY_INTERACTIONS, 0)
        val lastActive = prefs.getLong(KEY_LAST_ACTIVE, 0L)
        val stale = lastActive == 0L || System.currentTimeMillis() - lastActive > 48L * 60L * 60L * 1000L
        val effectiveMood = if (stale) "neutro" else mood
        val memories = readMemories(prefs.getString(KEY_MEMORIES, null))
        val familiarity = when {
            interactions >= 100 -> "conversa já familiar"
            interactions >= 20 -> "familiaridade em desenvolvimento"
            else -> "início da convivência"
        }
        return buildString {
            appendLine("CONTEXTO ADAPTATIVO LOCAL")
            appendLine("Tom recente estimado pela linguagem (pista temporária, não certeza): $effectiveMood.")
            appendLine("Continuidade: $familiarity. Não force intimidade por causa disso.")
            if (memories.isNotEmpty()) {
                appendLine("Preferências e fatos que o usuário expressou explicitamente:")
                memories.forEach { appendLine("- $it") }
            }
            append("Use esses dados apenas quando forem relevantes. Não diga que está lembrando algo se isso não ajudar.")
        }
    }

    @Synchronized
    fun clear(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().clear().apply()
    }

    private fun detectTone(text: String): String {
        val positive = listOf("kkkk", "haha", "adorei", "perfeito", "obrigado", "obrigada", "legal", "amei", "feliz", "boa ideia")
        val frustrated = listOf("não funciona", "nao funciona", "erro", "bug", "irritado", "frustrado", "que saco", "droga", "problema")
        val tired = listOf("cansado", "cansada", "exausto", "exausta", "sono", "desanimado", "desanimada")
        val worried = listOf("preocupado", "preocupada", "ansioso", "ansiosa", "medo", "receio", "triste", "difícil")
        return when {
            frustrated.any(text::contains) -> "frustração ou dificuldade"
            tired.any(text::contains) -> "cansaço"
            worried.any(text::contains) -> "preocupação ou tristeza"
            positive.any(text::contains) -> "descontraído ou positivo"
            else -> "neutro"
        }
    }

    private fun extractExplicitPreference(message: String): String? {
        val clean = message.trim().replace(Regex("\\s+"), " ")
        val lower = clean.lowercase(Locale.ROOT)
        val markers = listOf("eu gosto de ", "eu prefiro ", "eu adoro ", "não gosto de ", "nao gosto de ",
            "lembre que ", "lembra que ", "quero que você ", "quero que voce ")
        if (markers.none(lower::contains)) return null
        return clean.take(MAX_MEMORY_CHARS).takeIf { it.length >= 12 }
    }

    private fun readMemories(raw: String?): List<String> {
        if (raw.isNullOrBlank()) return emptyList()
        return try {
            val array = JSONArray(raw)
            buildList {
                for (index in 0 until array.length()) {
                    val value = array.optString(index).trim()
                    if (value.isNotBlank()) add(value.take(MAX_MEMORY_CHARS))
                }
            }.takeLast(MAX_MEMORIES)
        } catch (_: Exception) {
            emptyList()
        }
    }
}
