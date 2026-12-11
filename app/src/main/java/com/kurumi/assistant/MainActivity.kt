package com.kurumi.assistant

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import java.util.Locale

class MainActivity : ComponentActivity(), TextToSpeech.OnInitListener {

    private var speechRecognizer: SpeechRecognizer? = null
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var pendingContactCommand: String? = null
    private var session = CommandEngine.Session()
    private val uiState = mutableStateOf(KurumiUiState())

    private val wakeReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != WakeWordService.ACTION_WAKE_EVENT) return
            val phrase = intent.getStringExtra(WakeWordService.EXTRA_RECOGNIZED_PHRASE).orEmpty()
            val command = intent.getStringExtra(WakeWordService.EXTRA_COMMAND).orEmpty()
            val alreadyExecuted = intent.getBooleanExtra(WakeWordService.EXTRA_EXECUTED_BACKGROUND, false)
            setHeard(phrase)
            when {
                command.isBlank() -> publishSpeech("Estou aqui. Qual é o comando?")
                alreadyExecuted -> publishSpeech("Comando executado: $command.")
                else -> runCommand(command)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        tts = TextToSpeech(this, this)
        setContent {
            val state = uiState.value
            KurumiScreen(
                state = state,
                startListening = {
                    ensureMicPermission { startSingleListen() }
                },
                stopListening = {
                    stopSingleListen()
                    stopWakeService()
                },
                setWakeMode = { enabled ->
                    if (enabled) ensureMicPermission { startWakeService() } else stopWakeService()
                },
                executeCommand = { runCommand(it) },
                confirmDial = { confirmDial() },
                cancelDial = { cancelDial() },
                pickChoice = { pickChoice(it) },
            )
        }
    }

    override fun onStart() {
        super.onStart()
        val filter = IntentFilter(WakeWordService.ACTION_WAKE_EVENT)
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(wakeReceiver, filter, RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            registerReceiver(wakeReceiver, filter)
        }
    }

    override fun onStop() {
        try {
            unregisterReceiver(wakeReceiver)
        } catch (_: IllegalArgumentException) {
        }
        super.onStop()
    }

    override fun onInit(status: Int) {
        ttsReady = status == TextToSpeech.SUCCESS
        if (ttsReady) {
            val result = tts?.setLanguage(Locale("pt", "BR"))
            if (result == TextToSpeech.LANG_MISSING_DATA || result == TextToSpeech.LANG_NOT_SUPPORTED) {
                setStatus("Voz em português indisponível.")
            }
        }
    }

    private fun ensureMicPermission(action: () -> Unit) {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            action()
        } else {
            pendingMicAction = action
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQUEST_MICROPHONE)
        }
    }

    private var pendingMicAction: (() -> Unit)? = null

    @Deprecated("Use Activity Result APIs in a future cleanup")
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQUEST_MICROPHONE) {
            if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) pendingMicAction?.invoke()
            else setStatus("Permissão do microfone necessária.")
            pendingMicAction = null
        } else if (requestCode == REQUEST_CONTACTS) {
            val command = pendingContactCommand
            pendingContactCommand = null
            if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED && command != null) {
                runCommand(command)
            } else {
                publishSpeech("Sem a permissão de contatos, não consigo pesquisar nomes ou números.")
            }
        }
    }

    private fun startWakeService() {
        val intent = Intent(this, WakeWordService::class.java).setAction(WakeWordService.ACTION_START)
        try {
            ContextCompat.startForegroundService(this, intent)
            setStatus("Kurumi ativa em segundo plano.")
        } catch (_: Exception) {
            setStatus("Não foi possível iniciar a escuta.")
        }
    }

    private fun stopWakeService() {
        stopService(Intent(this, WakeWordService::class.java))
        setStatus("Escuta em segundo plano desativada.")
    }

    private fun startSingleListen() {
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            setStatus("Reconhecimento de voz indisponível.")
            return
        }
        stopSingleListen()
        speechRecognizer = SpeechRecognizer.createSpeechRecognizer(this)
        speechRecognizer?.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) = setStatus("Estou ouvindo…")
            override fun onBeginningOfSpeech() = setStatus("Ouvindo sua voz…")
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() = setStatus("Processando…")
            override fun onError(error: Int) = setStatus("Não consegui entender. Tente novamente.")
            override fun onResults(results: Bundle?) {
                val spoken = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
                if (spoken.isNotBlank()) runCommand(spoken) else setStatus("Nenhuma fala reconhecida.")
            }
            override fun onPartialResults(partialResults: Bundle?) {}
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "pt-BR")
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
        }
        try {
            speechRecognizer?.startListening(intent)
        } catch (_: Exception) {
            setStatus("Falha ao iniciar o microfone.")
        }
    }

    private fun stopSingleListen() {
        try {
            speechRecognizer?.cancel()
            speechRecognizer?.destroy()
        } catch (_: Exception) {
        }
        speechRecognizer = null
    }

    private fun say(text: String) {
        if (ttsReady) tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "kurumi_reply")
    }

    private fun runCommand(raw: String) {
        val result = CommandEngine(this).execute(raw, allowActivityLaunch = true, session = session)
        if (result.requiresContactsPermission) {
            pendingContactCommand = raw
            uiState.value = uiState.value.copy(heard = raw, status = "Aguardando autorização para acessar contatos…")
            requestPermissions(arrayOf(Manifest.permission.READ_CONTACTS), REQUEST_CONTACTS)
            return
        }
        applyResult(result, heard = raw)
    }

    private fun confirmDial() {
        val contact = session.pendingDial ?: return
        applyResult(CommandEngine(this).openDialer(contact))
    }

    private fun cancelDial() {
        applyResult(CommandEngine.Result("Cancelei. O discador não foi aberto.", executed = true))
    }

    private fun pickChoice(index: Int) {
        val contact = session.choices.getOrNull(index) ?: return
        applyResult(CommandEngine(this).presentChoice(contact, session.choicesAreCalls), heard = contact.name)
    }

    private fun applyResult(result: CommandEngine.Result, heard: String? = null) {
        session = CommandEngine.Session(
            choices = result.choices,
            choicesAreCalls = result.choiceIntentCall,
            pendingDial = result.pendingDial,
        )
        say(result.message)
        uiState.value = uiState.value.copy(
            heard = heard ?: uiState.value.heard,
            response = result.message,
            status = "Pronta para receber comandos.",
            choices = result.choices,
            pendingDial = result.pendingDial,
        )
    }

    private fun publishSpeech(text: String) {
        say(text)
        uiState.value = uiState.value.copy(response = text)
    }

    private fun setStatus(value: String) {
        uiState.value = uiState.value.copy(status = value)
    }

    private fun setHeard(value: String) {
        uiState.value = uiState.value.copy(heard = value)
    }

    override fun onDestroy() {
        stopSingleListen()
        tts?.stop()
        tts?.shutdown()
        super.onDestroy()
    }

    companion object {
        private const val REQUEST_MICROPHONE = 101
        private const val REQUEST_CONTACTS = 102
    }
}

private data class KurumiUiState(
    val status: String = "Pronta para receber comandos.",
    val heard: String = "—",
    val response: String = "Olá! Sou Kurumi. Como posso ajudar?",
    val choices: List<PhoneController.Contact> = emptyList(),
    val pendingDial: PhoneController.Contact? = null,
)

@Composable
private fun KurumiScreen(
    state: KurumiUiState,
    startListening: () -> Unit,
    stopListening: () -> Unit,
    setWakeMode: (Boolean) -> Unit,
    executeCommand: (String) -> Unit,
    confirmDial: () -> Unit,
    cancelDial: () -> Unit,
    pickChoice: (Int) -> Unit,
) {
    var wakeEnabled by remember { mutableStateOf(false) }
    var command by remember { mutableStateOf("") }
    val scroll = rememberScrollState()

    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = androidx.compose.ui.graphics.Color(0xFF9B8CFF),
            secondary = androidx.compose.ui.graphics.Color(0xFF55D6E8),
            background = androidx.compose.ui.graphics.Color(0xFF10111A),
            surface = androidx.compose.ui.graphics.Color(0xFF191B28),
        ),
    ) {
        Scaffold(containerColor = MaterialTheme.colorScheme.background) { padding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .verticalScroll(scroll)
                    .padding(22.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("KURUMI", style = MaterialTheme.typography.headlineMedium, color = MaterialTheme.colorScheme.primary)
                        Text("ASSISTENTE ANDROID", color = MaterialTheme.colorScheme.secondary)
                    }
                    Text("0.4.0")
                }

                Spacer(Modifier.height(28.dp))
                Surface(shape = CircleShape, color = MaterialTheme.colorScheme.surface, modifier = Modifier.size(148.dp)) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(Icons.Default.Mic, contentDescription = "Microfone", tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(68.dp))
                    }
                }
                Spacer(Modifier.height(16.dp))
                Text(state.status)
                Spacer(Modifier.height(18.dp))

                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Button(onClick = {
                        wakeEnabled = false
                        setWakeMode(false)
                        startListening()
                    }) {
                        Icon(Icons.Default.Mic, contentDescription = null)
                        Spacer(Modifier.width(6.dp))
                        Text("Falar")
                    }
                    OutlinedButton(onClick = {
                        wakeEnabled = !wakeEnabled
                        setWakeMode(wakeEnabled)
                    }) {
                        Icon(if (wakeEnabled) Icons.Default.MicOff else Icons.Default.Mic, contentDescription = null)
                        Spacer(Modifier.width(6.dp))
                        Text(if (wakeEnabled) "Desativar voz" else "Ativar Kurumi")
                    }
                }

                Spacer(Modifier.height(18.dp))
                OutlinedTextField(
                    value = command,
                    onValueChange = { command = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Digite um comando") },
                    singleLine = true,
                )
                Button(
                    onClick = {
                        val current = command.trim()
                        if (current.isNotEmpty()) {
                            executeCommand(current)
                            command = ""
                        }
                    },
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                    enabled = command.isNotBlank(),
                ) { Text("Executar comando") }

                Spacer(Modifier.height(16.dp))
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(14.dp)) {
                        Text("VOCÊ DISSE")
                        Text(state.heard)
                        Spacer(Modifier.height(10.dp))
                        Text("KURUMI")
                        Text(state.response)
                    }
                }

                if (state.choices.isNotEmpty()) {
                    Spacer(Modifier.height(12.dp))
                    Text("Escolha um contato. Eu não ligo por conta própria.", style = MaterialTheme.typography.bodySmall)
                    state.choices.forEachIndexed { index, contact ->
                        OutlinedButton(
                            onClick = { pickChoice(index) },
                            modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                        ) {
                            Column(Modifier.fillMaxWidth()) {
                                Text("${index + 1}. ${contact.name}")
                                Text("${contact.label.ifBlank { "Telefone" }} · ${contact.number}")
                            }
                        }
                    }
                }

                state.pendingDial?.let { contact ->
                    Spacer(Modifier.height(12.dp))
                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(14.dp)) {
                            Text("Confirmar discador")
                            Text("${contact.name} · ${contact.label.ifBlank { "Telefone" }}")
                            Text(contact.number)
                            Text(
                                "O número só vai preenchido. A chamada começa se você tocar em ligar no app Telefone.",
                                style = MaterialTheme.typography.bodySmall,
                            )
                            Spacer(Modifier.height(10.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(onClick = confirmDial) { Text("Abrir discador") }
                                OutlinedButton(onClick = cancelDial) { Text("Cancelar") }
                            }
                        }
                    }
                }

                Spacer(Modifier.height(12.dp))
                Text(
                    "Teste: ligar para mãe · encontrar João · qual o telefone da Maria · opção 2 · sim",
                    style = MaterialTheme.typography.bodySmall,
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    "Em segundo plano a Kurumi não lê contatos nem abre o discador.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.secondary,
                )
                Spacer(Modifier.height(4.dp))
                OutlinedButton(onClick = stopListening, modifier = Modifier.fillMaxWidth()) {
                    Text("Parar escuta")
                }
            }
        }
    }
}
