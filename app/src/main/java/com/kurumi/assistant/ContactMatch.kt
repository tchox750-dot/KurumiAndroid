package com.kurumi.assistant

import java.text.Normalizer
import java.util.Locale

/**
 * Name matching shared by the contact lookup and the follow-up chooser.
 * Tier 3 is an exact name, 2 starts with the request, 1 is loose whole words.
 * Matching never uses a raw substring, so "ana" does not hit "mariana".
 */
internal object ContactMatch {
    private val labelHints = listOf("celular", "casa", "trabalho", "comercial", "principal")
    private val ordinals = listOf(
        listOf("1", "um", "primeira", "primeiro"),
        listOf("2", "dois", "segunda", "segundo"),
        listOf("3", "tres", "terceira", "terceiro"),
        listOf("4", "quatro", "quarta", "quarto"),
        listOf("5", "cinco", "quinta", "quinto"),
        listOf("6", "seis", "sexta", "sexto"),
    )

    fun normalize(value: String): String {
        return Normalizer.normalize(value.lowercase(Locale("pt", "BR")), Normalizer.Form.NFD)
            .replace(Regex("\\p{Mn}+"), "")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    fun commandText(original: String): String {
        return normalize(original)
            .replace(Regex("\\bkurumi\\b"), " ")
            .replace(Regex("\\b(por favor|pfv)\\b"), " ")
            .replace(Regex("\\s+"), " ")
            .trim { it.isWhitespace() || it in ",.!?:;" }
    }

    fun nameTier(candidate: String, query: String): Int {
        if (candidate.isBlank() || query.isBlank()) return 0
        if (candidate == query) return 3
        val cw = candidate.split(" ").filter { it.isNotBlank() }
        val qw = query.split(" ").filter { it.isNotBlank() }
        if (qw.isEmpty() || !qw.all { it in cw }) return 0
        if (qw.size == cw.size) return 3
        if (cw.firstOrNull() == qw.firstOrNull()) return 2
        return 1
    }

    fun prepareQuery(requestedName: String): String {
        return normalize(applyAlias(cleanName(requestedName)))
    }

    fun splitLabel(value: String): Pair<String, String?> {
        var name = cleanName(value)
        for (hint in labelHints) {
            if (name.endsWith(" $hint")) {
                val stripped = name.removeSuffix(" $hint").trim()
                if (stripped.isNotEmpty()) return stripped to canonicalHint(hint)
            }
            if (name.startsWith("$hint ")) {
                val stripped = name.removePrefix("$hint ").trim()
                if (stripped.isNotEmpty()) return stripped to canonicalHint(hint)
            }
        }
        return name to null
    }

    fun canonicalHint(value: String): String {
        val normalized = normalize(value)
        return if (normalized.contains("comercial")) "trabalho" else normalized
    }

    fun choiceIndex(command: String): Int? {
        Regex("^(\\d+)$").find(command)?.groupValues?.get(1)?.toIntOrNull()?.let { return it - 1 }
        Regex("^(?:opcao|numero|a opcao|opcao numero)\\s+(\\d+)$")
            .find(command)?.groupValues?.get(1)?.toIntOrNull()?.let { return it - 1 }
        ordinals.forEachIndexed { index, words ->
            if (words.any { command == it || command == "a $it" || command == "o $it" || command == "opcao $it" }) {
                return index
            }
        }
        return null
    }

    fun digits(value: String): String = value.filter { it.isDigit() }

    private fun cleanName(value: String): String {
        return normalize(value).removePrefix("o ").removePrefix("a ").trim()
    }

    private fun applyAlias(value: String): String {
        return when (value) {
            "minha mae" -> "mae"
            "meu pai" -> "pai"
            "meu irmao" -> "irmao"
            "minha irma" -> "irma"
            else -> value
        }
    }
}
