package com.kurumi.assistant

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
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
    private var continuousListening = false
    private val listenHandler = Handler(Looper.getMainLooper())
    private val restartListening = Runnable {
        if (continuousListening) startListeningCycle()
    }
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var utteranceCounter = 0
    private var resumeListeningAfterContactsPermission = false
    private var pendingWidgetPermission = false
    private var pendingContactCommand: String? = null
    private var session = CommandEngine.Session()
    private val uiState = mutableStateOf(KurumiUiState())

    private val wakeReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                WakeWordService.ACTION_STATUS -> {
                    val listening = intent.getBooleanExtra(WakeWordService.EXTRA_LISTENING, false)
                    uiState.value = uiState.value.copy(isWidgetListening = listening)
                    return
                }
                KurumiBubbleService.ACTION_WIDGET_STATUS -> {
                    val visible = intent.getBooleanExtra(KurumiBubbleService.EXTRA_WIDGET_VISIBLE, false)
                    uiState.value = uiState.value.copy(isWidgetVisible = visible)
                    return
                }
                WakeWordService.ACTION_WAKE_EVENT -> Unit
                else -> return
            }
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
                    if (uiState.value.isWidgetVisible) pauseWakeService() else stopWakeService()
                },
                enableWidget = { enableBubbleWidget() },
                disableWidget = { disableBubbleWidget() },
                setWakeMode = { enabled ->
                    if (enabled) {
                        stopSingleListen()
                        ensureMicPermission { startWakeService() }
                    } else {
                        if (uiState.value.isWidgetVisible) pauseWakeService() else stopWakeService()
                    }
                },
                executeCommand = { runCommand(it) },
                confirmDial = { confirmDial() },
                cancelDial = { cancelDial() },
                pickChoice = { pickChoice(it) },
            )
        }
    }

    override fun onResume() {
        super.onResume()
        if (pendingWidgetPermission) {
            pendingWidgetPermission = false
            if (Settings.canDrawOverlays(this)) {
                ensureMicPermission { startBubbleWidgetNow() }
            } else {
                setStatus("A permissão para mostrar a bolinha não foi concedida.")
            }
        }
    }

    override fun onStart() {
        super.onStart()
        val filter = IntentFilter(WakeWordService.ACTION_WAKE_EVENT).apply {
            addAction(WakeWordService.ACTION_STATUS)
            addAction(KurumiBubbleService.ACTION_WIDGET_STATUS)
        }
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(wakeReceiver, filter, RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            registerReceiver(wakeReceiver, filter)
        }
    }

    override fun onStop() {
        if (continuousListening) {
            stopSingleListen()
            setStatus("Escuta contínua pausada porque a Kurumi saiu de primeiro plano.")
        }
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
                ttsReady = false
                setStatus("Voz em português indisponível.")
            } else {
                tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) {
                        listenHandler.post {
                            if (continuousListening) setStatus("Kurumi está respondendo…")
                        }
                    }

                    override fun onDone(utteranceId: String?) {
                        listenHandler.post {
                            if (continuousListening) scheduleListeningRestart(350L)
                        }
                    }

                    @Deprecated("Deprecated by Android")
                    override fun onError(utteranceId: String?) {
                        listenHandler.post {
                            if (continuousListening) scheduleListeningRestart(1000L)
                        }
                    }

                    override fun onError(utteranceId: String?, errorCode: Int) {
                        onError(utteranceId)
                    }
                })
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
            val shouldResume = resumeListeningAfterContactsPermission
            resumeListeningAfterContactsPermission = false
            if (shouldResume) {
                continuousListening = true
                uiState.value = uiState.value.copy(isListening = true)
            }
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

    private fun pauseWakeService() {
        try {
            startService(
                Intent(this, WakeWordService::class.java)
                    .setAction(WakeWordService.ACTION_PAUSE_LISTENING),
            )
            setStatus("Escuta pausada. A bolinha continua disponível.")
        } catch (_: Exception) {
            setStatus("Não consegui pausar a escuta.")
        }
    }

    private fun stopWakeService() {
        try {
            startService(
                Intent(this, WakeWordService::class.java)
                    .setAction(WakeWordService.ACTION_STOP),
            )
        } catch (_: Exception) {
            stopService(Intent(this, WakeWordService::class.java))
        }
        setStatus("Escuta em segundo plano desativada.")
    }

    private fun enableBubbleWidget() {
        if (!Settings.canDrawOverlays(this)) {
            pendingWidgetPermission = true
            setStatus("Autorize a janela flutuante para colocar a Kurumi sobre os aplicativos.")
            try {
                startActivity(
                    Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:$packageName"),
                    ),
                )
            } catch (_: Exception) {
                pendingWidgetPermission = false
                setStatus("Não consegui abrir a tela de permissão da janela flutuante.")
            }
            return
        }
        ensureMicPermission { startBubbleWidgetNow() }
    }

    private fun startBubbleWidgetNow() {
        try {
            ContextCompat.startForegroundService(
                this,
                Intent(this, WakeWordService::class.java)
                    .setAction(WakeWordService.ACTION_WIDGET_IDLE),
            )
            startService(Intent(this, KurumiBubbleService::class.java))
            uiState.value = uiState.value.copy(isWidgetVisible = true)
            setStatus("Mini widget da Kurumi ativado. Toque na bolinha para começar a ouvir.")
        } catch (_: Exception) {
            uiState.value = uiState.value.copy(isWidgetVisible = false)
            setStatus("Não consegui ativar o mini widget. Confira as permissões e tente novamente.")
        }
    }

    private fun disableBubbleWidget() {
        stopService(Intent(this, KurumiBubbleService::class.java))
        stopWakeService()
        uiState.value = uiState.value.copy(isWidgetVisible = false)
    }

    /**
     * Keeps the microphone session active while the screen is in the foreground.
     * SpeechRecognizer handles one utterance at a time, so each result is followed
     * by a short pause and a fresh recognition session.
     */
    private fun startSingleListen() {
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            setStatus("Reconhecimento de voz indisponível neste aparelho.")
            return
        }
        stopSingleListen()
        continuousListening = true
        uiState.value = uiState.value.copy(isListening = true)
        setStatus("Escuta contínua ativada. Pode falar; vou continuar ouvindo após cada comando.")
        startListeningCycle()
    }

    private fun startListeningCycle() {
        if (!continuousListening) return
        destroySpeechRecognizer()

        val current = try {
            SpeechRecognizer.createSpeechRecognizer(this)
        } catch (_: Exception) {
            setStatus("Não consegui iniciar o reconhecimento. Vou tentar novamente.")
            scheduleListeningRestart(1400L)
            return
        }
        speechRecognizer = current
        current.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) = setStatus("Estou ouvindo. Pode falar.")
            override fun onBeginningOfSpeech() = setStatus("Ouvindo sua voz…")
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() = setStatus("Processando sua fala…")
            override fun onError(error: Int) {
                val message = when (error) {
                    SpeechRecognizer.ERROR_NO_MATCH,
                    SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "Não captei a fala."
                    SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "O reconhecimento de voz ficou ocupado."
                    SpeechRecognizer.ERROR_NETWORK,
                    SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "O serviço de reconhecimento está sem conexão."
                    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "A permissão do microfone foi perdida."
                    else -> "O reconhecimento falhou (código $error)."
                }
                setStatus("$message Tentando ouvir novamente…")
                scheduleListeningRestart(if (error == SpeechRecognizer.ERROR_NO_MATCH ||
                    error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT) 650L else 1400L)
            }
            override fun onResults(results: Bundle?) {
                val spoken = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull().orEmpty()
                if (spoken.isNotBlank()) {
                    runCommand(spoken)
                } else {
                    setStatus("Não captei a fala. Continuarei ouvindo.")
                    scheduleListeningRestart(700L)
                }
            }
            override fun onPartialResults(partialResults: Bundle?) {}
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })

        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "pt-BR")
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "pt-BR")
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1100)
        }
        try {
            current.startListening(intent)
        } catch (_: Exception) {
            setStatus("Falha ao iniciar o microfone. Tentando novamente…")
            scheduleListeningRestart(1400L)
        }
    }

    private fun scheduleListeningRestart(delayMillis: Long) {
        if (!continuousListening) return
        listenHandler.removeCallbacks(restartListening)
        listenHandler.postDelayed(restartListening, delayMillis)
    }

    private fun destroySpeechRecognizer() {
        try {
            speechRecognizer?.cancel()
            speechRecognizer?.destroy()
        } catch (_: Exception) {
        }
        speechRecognizer = null
    }

    private fun stopSingleListen() {
        continuousListening = false
        listenHandler.removeCallbacksAndMessages(null)
        destroySpeechRecognizer()
        uiState.value = uiState.value.copy(isListening = false)
    }

    private fun say(text: String) {
        if (ttsReady) {
            val utteranceId = "kurumi_reply_${++utteranceCounter}"
            val result = tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, utteranceId)
            if ((result == null || result == TextToSpeech.ERROR) && continuousListening) {
                scheduleListeningRestart(1000L)
            }
        } else if (continuousListening) {
            // Do not leave continuous recognition paused if Android TTS is unavailable.
            scheduleListeningRestart(1000L)
        }
    }

    private fun runCommand(raw: String) {
        val result = CommandEngine(this).execute(raw, allowActivityLaunch = true, session = session)
        if (result.requiresContactsPermission) {
            pendingContactCommand = raw
            resumeListeningAfterContactsPermission = continuousListening
            stopSingleListen()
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
            status = if (continuousListening) "Comando processado. Continuo ouvindo." else "Pronta para receber comandos.",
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
    val isListening: Boolean = false,
    val isWidgetListening: Boolean = false,
    val isWidgetVisible: Boolean = false,
    val choices: List<PhoneController.Contact> = emptyList(),
    val pendingDial: PhoneController.Contact? = null,
)

@Composable
private fun KurumiScreen(
    state: KurumiUiState,
    startListening: () -> Unit,
    stopListening: () -> Unit,
    setWakeMode: (Boolean) -> Unit,
    enableWidget: () -> Unit,
    disableWidget: () -> Unit,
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
                        if (state.isListening) {
                            wakeEnabled = false
                            stopListening()
                        } else {
                            wakeEnabled = false
                            setWakeMode(false)
                            startListening()
                        }
                    }) {
                        Icon(
                            if (state.isListening) Icons.Default.MicOff else Icons.Default.Mic,
                            contentDescription = null,
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(if (state.isListening) "Parar microfone" else "Ouvir continuamente")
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

                Spacer(Modifier.height(12.dp))
                OutlinedButton(
                    onClick = { if (state.isWidgetVisible) disableWidget() else enableWidget() },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(if (state.isWidgetVisible) "Desativar mini widget flutuante" else "Ativar mini widget flutuante")
                }
                Text(
                    if (state.isWidgetVisible) "A bolinha da Kurumi está disponível sobre os outros aplicativos."
                    else "Crie uma bolinha flutuante para chamar a Kurumi sem abrir o aplicativo.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.secondary,
                )
                if (state.isWidgetVisible) {
                    Text(
                        if (state.isWidgetListening) "Estado da bolinha: ouvindo."
                        else "Estado da bolinha: pausada.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.secondary,
                    )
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
                OutlinedButton(onClick = {
                    wakeEnabled = false
                    stopListening()
                }, modifier = Modifier.fillMaxWidth()) {
                    Text("Desativar toda a escuta")
                }
            }
        }
    }
}
