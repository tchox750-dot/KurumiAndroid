package com.kurumi.assistant

import android.app.Activity
import android.os.Bundle
import android.text.InputType
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.util.concurrent.Executors

class AiSettingsActivity : Activity() {
    private lateinit var apiKeyInput: EditText
    private lateinit var visionModelInput: EditText
    private lateinit var reasoningModelInput: EditText
    private lateinit var status: TextView
    private val executor = Executors.newSingleThreadExecutor()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildScreen()
    }

    private fun buildScreen() {
        val lavender = 0xFFC3A3FF.toInt()
        val background = 0xFF090811.toInt()
        val panel = 0xFF171323.toInt()
        val white = 0xFFF5F0FF.toInt()
        val muted = 0xFFAAA2BD.toInt()
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(22, 28, 22, 28)
            setBackgroundColor(background)
        }
        fun heading(value: String, size: Float = 18f, color: Int = white) {
            content.addView(TextView(this).apply {
                text = value; textSize = size; setTextColor(color); setPadding(0, 8, 0, 8)
            })
        }
        fun field(hintText: String, value: String, secret: Boolean = false): EditText {
            val edit = EditText(this).apply {
                hint = hintText; setText(value); setTextColor(white); setHintTextColor(muted)
                textSize = 14f; setPadding(14, 12, 14, 12); setBackgroundColor(panel)
                inputType = if (secret) InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                    else InputType.TYPE_CLASS_TEXT
                isSingleLine = true
            }
            content.addView(edit, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = 6; bottomMargin = 12 })
            return edit
        }
        fun action(label: String, onClick: () -> Unit) {
            content.addView(Button(this).apply { text = label; setOnClickListener { onClick() } },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = 6; bottomMargin = 6 })
        }

        heading("KURUMI // INTELIGÊNCIA ARTIFICIAL", 17f, lavender)
        heading("Configuração de testes · Groq", 13f, muted)
        heading("Chave da API Groq", 14f, lavender)
        apiKeyInput = field(
            if (SecureApiKeyStore.hasKey(this)) "Chave salva · digite outra para substituir"
            else "Cole aqui sua chave gsk_…", "", secret = true)
        heading("Modelo de visão", 14f, lavender)
        val savedModels = getSharedPreferences("kurumi_ai_settings", MODE_PRIVATE)
        visionModelInput = field("ID do modelo visual", savedModels.getString("vision_model", GroqApiClient.DEFAULT_VISION_MODEL) ?: GroqApiClient.DEFAULT_VISION_MODEL)
        heading("Modelo de raciocínio", 14f, lavender)
        reasoningModelInput = field("ID do modelo de raciocínio", savedModels.getString("reasoning_model", GroqApiClient.DEFAULT_REASONING_MODEL) ?: GroqApiClient.DEFAULT_REASONING_MODEL)
        heading("A chave é criptografada com Android Keystore e fica neste aparelho. Isso protege o armazenamento local, mas não equivale a um backend: alguém com controle avançado do aparelho pode extraí-la. Não compartilhe APKs com sua chave.", 11f, muted)
        heading("As imagens só são enviadas ao Groq quando você abre a visão e toca em Capturar e analisar. Não há transmissão contínua.", 11f, muted)
        status = TextView(this).apply {
            text = if (SecureApiKeyStore.hasKey(this@AiSettingsActivity)) "Chave configurada."
                else "Configure uma chave para ativar a análise online."
            setTextColor(lavender); textSize = 12f; setPadding(0, 14, 0, 14)
        }
        content.addView(status)
        action("Salvar configurações") { saveSettings() }
        action("Testar conexão com Groq") { testConnection() }
        action("Apagar chave salva") {
            SecureApiKeyStore.clear(this); apiKeyInput.setText("")
            status.text = "Chave removida deste aparelho."
        }
        action("Voltar") { finish() }
        setContentView(ScrollView(this).apply { addView(content) })
    }

    private fun saveSettings() {
        val key = apiKeyInput.text.toString().trim()
        if (key.isNotEmpty()) {
            try { SecureApiKeyStore.save(this, key) }
            catch (error: Exception) {
                status.text = "Não consegui salvar a chave: ${error.localizedMessage ?: "erro"}"; return
            }
        }
        getSharedPreferences("kurumi_ai_settings", MODE_PRIVATE).edit()
            .putString("vision_model", visionModelInput.text.toString().trim()
                .ifBlank { GroqApiClient.DEFAULT_VISION_MODEL })
            .putString("reasoning_model", reasoningModelInput.text.toString().trim()
                .ifBlank { GroqApiClient.DEFAULT_REASONING_MODEL })
            .apply()
        status.text = if (SecureApiKeyStore.hasKey(this))
            "Configurações salvas com segurança neste aparelho."
        else "Modelos salvos. Falta configurar a chave Groq."
    }

    private fun testConnection() {
        val key = apiKeyInput.text.toString().trim().ifBlank {
            SecureApiKeyStore.read(this).orEmpty()
        }
        if (key.isBlank()) { status.text = "Insira sua chave Groq antes de testar."; return }
        status.text = "Testando conexão…"
        executor.execute {
            val result = try { GroqApiClient.testConnection(key) }
                catch (error: Exception) { error.localizedMessage ?: "Falha ao conectar." }
            runOnUiThread { status.text = result }
        }
    }

    override fun onDestroy() {
        executor.shutdown()
        super.onDestroy()
    }
}
