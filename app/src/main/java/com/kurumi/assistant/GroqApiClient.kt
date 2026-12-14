package com.kurumi.assistant

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.TimeUnit

object GroqApiClient {
    const val DEFAULT_VISION_MODEL = "qwen/qwen3.8-27b"
    const val DEFAULT_REASONING_MODEL = "openai/gpt-oss-120b"
    private const val BASE_URL = "https://api.groq.com/openai/v1"
    private val http = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(90, TimeUnit.SECONDS)
        .writeTimeout(45, TimeUnit.SECONDS)
        .build()

    fun testConnection(apiKey: String): String {
        val request = Request.Builder().url("$BASE_URL/models")
            .header("Authorization", "Bearer $apiKey").get().build()
        http.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IllegalStateException(errorMessage(response.code, response.body?.string()))
            return "Conexão com Groq confirmada."
        }
    }

    /** Context-aware text conversation. The caller supplies the bounded local history. */
    fun chat(
        userText: String,
        history: List<ConversationTurn>,
        apiKey: String,
        model: String = DEFAULT_REASONING_MODEL,
    ): String {
        val messages = JSONArray()
            .put(JSONObject().put("role", "system").put("content", """
                Você é Kurumi Tokisaki, uma presença elegante, observadora, espirituosa e levemente provocadora.
                Fale em português brasileiro natural, como numa conversa contínua com alguém conhecido.
                Responda ao contexto anterior; não reinicie a conversa nem repita saudações a cada turno.
                Seja concisa por padrão, mas aprofunde quando a pessoa pedir. Faça uma pergunta de continuidade
                apenas quando ela ajudar a conversa, sem terminar toda resposta com perguntas artificiais.
                Não afirme ter visto, ouvido ou executado algo que não recebeu ou não executou.
                Para comandos do aparelho, explique quando a ação precisa ser feita pelo módulo nativo.
                Retorne somente texto simples, sem Markdown, asteriscos, barras, tabelas ou blocos de código.
                Uma risadinha característica como "Kufu-fufu" pode aparecer ocasionalmente, sem exagero.
            """.trimIndent()))
        history.takeLast(24).forEach { turn ->
            messages.put(JSONObject().put("role", turn.role).put("content", turn.content))
        }
        messages.put(JSONObject().put("role", "user").put("content", userText))
        return chatCompletion(apiKey, model, messages, maxTokens = 650)
    }

    /** Sends one still image only after the user explicitly requested a capture. */
    fun analyzeImage(
        imageFile: File,
        question: String,
        apiKey: String,
        visionModel: String = DEFAULT_VISION_MODEL,
        reasoningModel: String = DEFAULT_REASONING_MODEL,
    ): String {
        val imageBase64 = Base64.encodeToString(prepareImage(imageFile), Base64.NO_WRAP)
        val prompt = """
            Você é a visão da Kurumi. Responda somente ao que o usuário perguntou.
            Não faça inspeção genérica e não procure validade, lote ou fabricação,
            a menos que o usuário pergunte sobre isso.
            Leia textos, marcas, logotipos e elementos que estejam realmente legíveis.
            Não deduza o conteúdo de uma caixa apenas pela cor, pelo desenho ou por uma palavra parcial.
            Não confunda marca, nome impresso ou emblema com o produto dentro da embalagem.
            Se não houver evidência suficiente, diga que não consegue confirmar e peça uma foto
            mais próxima, de frente e com boa iluminação. Nunca invente marca, produto, texto ou data.
            Diferencie o que está visível do que é hipótese.
            Responda em português brasileiro, texto simples, sem Markdown, asteriscos, barras,
            listas decorativas, tabelas ou blocos de código. Seja breve e natural.
            Pergunta do usuário: ${question.ifBlank { "Descreva apenas os elementos claramente visíveis." }}
        """.trimIndent()
        val visionMessages = JSONArray().put(JSONObject().put("role", "user").put(
            "content", JSONArray()
                .put(JSONObject().put("type", "text").put("text", prompt))
                .put(JSONObject().put("type", "image_url").put("image_url",
                    JSONObject().put("url", "data:image/jpeg;base64,$imageBase64"))),
        ))
        val visionResult = chatCompletion(apiKey, visionModel, visionMessages)
        val uncertain = listOf("não consegui confirmar", "nao consegui confirmar", "ilegível",
            "ilegivel", "incerto", "incerta", "baixa confiança", "não está claro",
            "nao esta claro", "pode ser", "talvez", "conflito").any { visionResult.lowercase().contains(it) }
        if (!uncertain || reasoningModel.isBlank()) return visionResult

        val reasoningPrompt = """
            Você é o segundo verificador de uma assistente visual. Você recebeu somente o relatório abaixo,
            não a imagem original. Verifique contradições, especialmente entre validade, fabricação e lote.
            Não crie datas. Se a evidência for insuficiente, recomende uma foto mais próxima e nítida.
            Responda em português brasileiro, com cautela e naturalidade.
            Pergunta original: $question
            Relatório visual: $visionResult
        """.trimIndent()
        return chatCompletion(apiKey, reasoningModel,
            JSONArray().put(JSONObject().put("role", "user").put("content", reasoningPrompt)))
    }

    private fun prepareImage(file: File): ByteArray {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        var sample = 1
        while (bounds.outWidth / sample > 1600 || bounds.outHeight / sample > 1600) sample *= 2
        val bitmap = BitmapFactory.decodeFile(file.absolutePath,
            BitmapFactory.Options().apply { inSampleSize = sample })
            ?: throw IllegalStateException("Não consegui preparar a imagem capturada.")
        return try {
            ByteArrayOutputStream().use { output ->
                if (!bitmap.compress(Bitmap.CompressFormat.JPEG, 84, output)) {
                    throw IllegalStateException("Falha ao comprimir a imagem.")
                }
                output.toByteArray()
            }
        } finally {
            bitmap.recycle()
        }
    }

    private fun chatCompletion(apiKey: String, model: String, messages: JSONArray, maxTokens: Int = 700): String {
        val payload = JSONObject().put("model", model).put("messages", messages)
            .put("max_completion_tokens", maxTokens)
        val request = Request.Builder().url("$BASE_URL/chat/completions")
            .header("Authorization", "Bearer $apiKey")
            .header("Content-Type", "application/json")
            .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()
        http.newCall(request).execute().use { response ->
            val body = response.body?.string()
            if (!response.isSuccessful) throw IllegalStateException(errorMessage(response.code, body))
            return JSONObject(body ?: throw IllegalStateException("Resposta vazia do Groq."))
                .getJSONArray("choices").getJSONObject(0).getJSONObject("message")
                .optString("content").takeIf { it.isNotBlank() }
                ?: throw IllegalStateException("O modelo não retornou uma resposta.")
        }
    }

    private fun errorMessage(code: Int, body: String?): String {
        val detail = try { JSONObject(body.orEmpty()).getJSONObject("error").optString("message") }
            catch (_: Exception) { body.orEmpty().take(220) }
        return when (code) {
            401 -> "Chave Groq inválida. Confira a chave nas configurações."
            429 -> "Limite ou cota do Groq atingidos. Aguarde ou confira o painel da conta."
            else -> "Groq retornou HTTP $code. $detail"
        }
    }
}
