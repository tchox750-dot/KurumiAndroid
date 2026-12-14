package com.kurumi.assistant

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.Uri
import java.io.File
import java.util.concurrent.Executors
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
import androidx.compose.animation.core.animateFloat
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import java.util.Locale

class MainActivity : ComponentActivity(), TextToSpeech.OnInitListener {

    private var speechRecognizer: SpeechRecognizer? = null
    private var continuousListening = false
    private var ttsSpeaking = false
    private val listenHandler = Handler(Looper.getMainLooper())
    private val restartListening = Runnable {
        if (continuousListening && !ttsSpeaking) startListeningCycle()
    }
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var utteranceCounter = 0
    private var resumeListeningAfterContactsPermission = false
    private var pendingWidgetPermission = false
    private var pendingContactCommand: String? = null
    private var session = CommandEngine.Session()
    private val uiState = mutableStateOf(KurumiUiState(messages = ConversationStore.read(this)))
    private val visionExecutor = Executors.newSingleThreadExecutor()
    private val chatExecutor = Executors.newSingleThreadExecutor()
    private var pendingVisionQuestion = ""
    private var pendingVisionImage: File? = null
    private var awaitingVisionQuestion = false
    private var activeVisionSession = false

    private val wakeReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                WakeWordService.ACTION_WAKE_EVENT -> {
                    val phrase = intent.getStringExtra(WakeWordService.EXTRA_RECOGNIZED_PHRASE).orEmpty()
                    val command = intent.getStringExtra(WakeWordService.EXTRA_COMMAND).orEmpty()
                    if (command.isNotBlank()) {
                        setHeard(phrase)
                        runCommand(command)
                    }
                    return
                }
                KurumiBubbleService.ACTION_SKIP_SPEECH -> {
                    tts?.stop()
                    startService(Intent(this@MainActivity, WakeWordService::class.java).setAction(WakeWordService.ACTION_RESUME_AFTER_TTS))
                    ttsSpeaking = false
                    uiState.value = uiState.value.copy(isSpeaking = false, voiceLevel = 0f)
                    publishSpeechActivity(false)
                    if (continuousListening) scheduleListeningRestart(250L)
                    setStatus("Parei a fala. Pode continuar.")
                    return
                }
                WakeWordService.ACTION_STATUS -> {
                    val listening = intent.getBooleanExtra(WakeWordService.EXTRA_LISTENING, false)
                    val level = intent.getFloatExtra(WakeWordService.EXTRA_VOICE_LEVEL, 0f)
                    uiState.value = uiState.value.copy(
                        isWidgetListening = listening,
                        voiceLevel = if (listening) level else if (uiState.value.isListening) uiState.value.voiceLevel else 0f,
                    )
                    return
                }
                KurumiBubbleService.ACTION_WIDGET_STATUS -> {
                    val visible = intent.getBooleanExtra(KurumiBubbleService.EXTRA_WIDGET_VISIBLE, false)
                    uiState.value = uiState.value.copy(isWidgetVisible = visible)
                    return
                }
                else -> return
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
                startVision = { startVisionMode("") },
                openAiSettings = { startActivity(Intent(this, AiSettingsActivity::class.java)) },
                clearConversation = { ConversationStore.clear(this); uiState.value = uiState.value.copy(messages = emptyList()) },
            )
        }
    }

    override fun onResume() {
        super.onResume()
        uiState.value = uiState.value.copy(messages = ConversationStore.read(this))
        consumeNotificationApproval(intent)
        if (pendingWidgetPermission) {
            pendingWidgetPermission = false
            if (Settings.canDrawOverlays(this)) {
                ensureMicPermission { startBubbleWidgetNow() }
            } else {
                setStatus("A permissão para mostrar a bolinha não foi concedida.")
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        consumeNotificationApproval(intent)
    }

    private fun consumeNotificationApproval(source: Intent?) {
        if (source?.getBooleanExtra(NotificationInboxService.EXTRA_OPEN_NOTIFICATION, false) != true) return
        source.removeExtra(NotificationInboxService.EXTRA_OPEN_NOTIFICATION)
        val prefs = getSharedPreferences(NotificationInboxService.PREFS, MODE_PRIVATE)
        val sender = prefs.getString(NotificationInboxService.KEY_SENDER, null)
        val message = prefs.getString(NotificationInboxService.KEY_TEXT, null)
        val app = prefs.getString(NotificationInboxService.KEY_APP, "mensagem")
        if (sender.isNullOrBlank() || message.isNullOrBlank()) {
            setStatus("Não encontrei uma mensagem disponível para leitura.")
            return
        }
        prefs.edit()
            .remove(NotificationInboxService.KEY_SENDER)
            .remove(NotificationInboxService.KEY_TEXT)
            .remove(NotificationInboxService.KEY_APP)
            .remove(NotificationInboxService.KEY_TIME)
            .apply()
        val spoken = "Mensagem de $sender pelo $app. $message"
        uiState.value = uiState.value.copy(
            heard = "Mensagem recebida: $sender",
            response = spoken,
            status = "Você autorizou a leitura da mensagem.",
        )
        listenHandler.postDelayed({ say(spoken) }, 700L)
    }

    override fun onStart() {
        super.onStart()
        getSharedPreferences("kurumi_runtime", MODE_PRIVATE).edit().putBoolean("activity_visible", true).apply()
        val filter = IntentFilter(WakeWordService.ACTION_WAKE_EVENT).apply {
            addAction(WakeWordService.ACTION_STATUS)
            addAction(KurumiBubbleService.ACTION_WIDGET_STATUS)
            addAction(KurumiBubbleService.ACTION_SKIP_SPEECH)
            addAction(WakeWordService.ACTION_WAKE_EVENT)
        }
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(wakeReceiver, filter, RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            registerReceiver(wakeReceiver, filter)
        }
    }

    override fun onStop() {
        getSharedPreferences("kurumi_runtime", MODE_PRIVATE).edit().putBoolean("activity_visible", false).apply()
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
                            // Never let the microphone recognizer capture Kurumi's own TTS output.
                            ttsSpeaking = true
                            startService(Intent(this@MainActivity, WakeWordService::class.java).setAction(WakeWordService.ACTION_PAUSE_FOR_TTS))
                            listenHandler.removeCallbacks(restartListening)
                            destroySpeechRecognizer()
                            uiState.value = uiState.value.copy(isSpeaking = true, voiceLevel = 0.35f)
                            publishSpeechActivity(true)
                            setStatus("Kurumi está respondendo…")
                        }
                    }

                    override fun onDone(utteranceId: String?) {
                        listenHandler.post {
                            ttsSpeaking = false
                            uiState.value = uiState.value.copy(isSpeaking = false, voiceLevel = 0f)
                            publishSpeechActivity(false)
                            if (continuousListening) scheduleListeningRestart(350L)
                            startService(Intent(this@MainActivity, WakeWordService::class.java).setAction(WakeWordService.ACTION_RESUME_AFTER_TTS))
                        }
                    }

                    @Deprecated("Deprecated by Android")
                    override fun onError(utteranceId: String?) {
                        listenHandler.post {
                            ttsSpeaking = false
                            uiState.value = uiState.value.copy(isSpeaking = false, voiceLevel = 0f)
                            publishSpeechActivity(false)
                            if (continuousListening) scheduleListeningRestart(1000L)
                            startService(Intent(this@MainActivity, WakeWordService::class.java).setAction(WakeWordService.ACTION_RESUME_AFTER_TTS))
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
        } else if (requestCode == REQUEST_CAMERA) {
            if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) launchVisionCamera()
            else publishSpeech("Preciso da sua autorização para usar a câmera. Ela permanece desligada até você pedir.")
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
        if (!continuousListening || ttsSpeaking) return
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
            override fun onReadyForSpeech(params: Bundle?) {
                uiState.value = uiState.value.copy(voiceLevel = 0f)
                setStatus("Estou ouvindo. Pode falar.")
            }
            override fun onBeginningOfSpeech() = setStatus("Ouvindo sua voz…")
            override fun onRmsChanged(rmsdB: Float) {
                val level = ((rmsdB + 2f) / 12f).coerceIn(0f, 1f)
                uiState.value = uiState.value.copy(voiceLevel = level)
            }
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {
                uiState.value = uiState.value.copy(voiceLevel = 0f)
                setStatus("Processando sua fala…")
            }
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
        if (!continuousListening || ttsSpeaking) return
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
        uiState.value = uiState.value.copy(isListening = false, voiceLevel = 0f)
    }

    private fun publishSpeechActivity(speaking: Boolean) {
        sendBroadcast(
            Intent(KurumiBubbleService.ACTION_SPEECH_STATE)
                .setPackage(packageName)
                .putExtra(KurumiBubbleService.EXTRA_SPEAKING, speaking),
        )
    }

    private fun say(text: String) {
        val spokenText = sanitizeForSpeech(text)
        if (spokenText.isBlank()) return
        if (ttsReady) {
            val utteranceId = "kurumi_reply_${++utteranceCounter}"
            val result = tts?.speak(spokenText, TextToSpeech.QUEUE_FLUSH, null, utteranceId)
            if ((result == null || result == TextToSpeech.ERROR) && continuousListening) {
                scheduleListeningRestart(1000L)
            }
        } else if (continuousListening) {
            // Do not leave continuous recognition paused if Android TTS is unavailable.
            scheduleListeningRestart(1000L)
        }
    }

    private fun sanitizeForSpeech(raw: String): String {
        return raw
            .replace(Regex("[*_~`|]"), " ")
            .replace(Regex("\\s*/\\s*"), ", ")
            .replace(Regex("(?m)^\\s{0,3}#{1,6}\\s*"), "")
            .replace(Regex("(?m)^\\s*[-+•]\\s+"), "")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    private fun runCommand(raw: String) {
        val normalized = raw.lowercase(Locale.ROOT)
        if (activeVisionSession && awaitingVisionQuestion) {
            val photo = pendingVisionImage
            awaitingVisionQuestion = false
            pendingVisionImage = null
            if (photo != null) analyzeCapturedVision(raw, photo.absolutePath)
            else publishSpeech("A foto não está mais disponível. Vamos observar novamente.")
            return
        }
        if (listOf("observe", "observa", "o que voce ve", "o que você vê", "olhe ao redor", "olha ao redor", "ver ao redor", "ativar camera", "ligar camera", "ligar câmera").any { normalized.contains(it) }) {
            startVisionMode(raw)
            return
        }
        if (listOf("desligar camera", "desligar câmera", "fechar camera", "fechar câmera", "parar visao", "parar visão").any { normalized.contains(it) }) {
            publishSpeech("A câmera já é desligada assim que termino a observação.")
            return
        }
        val parsedAction = CommandEngine(this).parse(raw)
        if (parsedAction is CommandEngine.Action.Unknown && session.choices.isEmpty() && session.pendingDial == null) {
            sendChatMessage(raw)
            return
        }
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

    private fun sendChatMessage(raw: String) {
        val message = raw.trim()
        if (message.isBlank()) return
        val apiKey = SecureApiKeyStore.read(this)
        if (apiKey.isNullOrBlank()) {
            publishSpeech("Para conversar comigo usando inteligência artificial, configure sua chave Groq nas configurações.")
            return
        }
        KurumiMemoryStore.observeUserMessage(this, message)
        val adaptiveContext = KurumiMemoryStore.promptContext(this)
        val historyBefore = ConversationStore.read(this)
        val updated = ConversationStore.append(this, "user", message)
        uiState.value = uiState.value.copy(
            heard = message,
            messages = updated,
            status = "Kurumi está pensando…",
        )
        val prefs = getSharedPreferences("kurumi_ai_settings", MODE_PRIVATE)
        val model = prefs.getString("reasoning_model", GroqApiClient.DEFAULT_REASONING_MODEL)
            ?: GroqApiClient.DEFAULT_REASONING_MODEL
        chatExecutor.execute {
            val answer = try {
                GroqApiClient.chat(message, historyBefore, apiKey, model, adaptiveContext)
            } catch (error: Exception) {
                "Tive um problema ao responder: ${error.localizedMessage ?: "não consegui acessar o modelo agora"}."
            }
            val saved = ConversationStore.append(this, "assistant", answer)
            runOnUiThread {
                uiState.value = uiState.value.copy(
                    messages = saved,
                    response = answer,
                    status = if (continuousListening) "Pode continuar. Estou ouvindo." else "Resposta pronta.",
                )
                say(answer)
            }
        }
    }

    private fun startVisionMode(question: String) {
        activeVisionSession = true
        pendingVisionQuestion = question
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            launchVisionCamera()
        } else {
            requestPermissions(arrayOf(Manifest.permission.CAMERA), REQUEST_CAMERA)
        }
    }

    private fun launchVisionCamera() {
        setStatus("Abrindo a visão da Kurumi. A câmera só ficará ativa nesta tela.")
        startService(Intent(this, WakeWordService::class.java).setAction(WakeWordService.ACTION_PAUSE_FOR_TTS))
        try {
            startActivityForResult(Intent(this, VisionCameraActivity::class.java), REQUEST_VISION)
        } catch (_: Exception) {
            publishSpeech("Não consegui abrir a câmera neste aparelho.")
        }
    }

    @Deprecated("Use Activity Result APIs in a future cleanup")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQUEST_VISION) {
            val description = if (resultCode == RESULT_OK) {
                data?.getStringExtra(VisionCameraActivity.EXTRA_VISION_DESCRIPTION)
            } else null
            val imagePath = data?.getStringExtra(VisionCameraActivity.EXTRA_VISION_IMAGE_PATH)
            if (!description.isNullOrBlank() && !imagePath.isNullOrBlank()) {
                val photo = File(imagePath)
                val initialQuestion = pendingVisionQuestion
                pendingVisionQuestion = ""
                val alreadyAsked = listOf("o que", "qual", "quem", "como", "me diga", "me fala", "me fale", "descreva", "identifique", "leia")
                    .any { initialQuestion.lowercase(Locale.ROOT).contains(it) }
                if (alreadyAsked) {
                    analyzeCapturedVision(initialQuestion, photo.absolutePath)
                } else {
                    pendingVisionImage = photo
                    awaitingVisionQuestion = true
                    publishSpeech("A foto está pronta, querido. O que deseja saber sobre ela? Pode perguntar sobre o objeto, a marca ou algum texto.")
                    if (uiState.value.isWidgetVisible) {
                        startService(Intent(this, WakeWordService::class.java).setAction(WakeWordService.ACTION_RESUME_LISTENING))
                    } else if (!continuousListening) ensureMicPermission { startSingleListen() }
                }
            } else {
                activeVisionSession = false
                setStatus("Observação encerrada. A câmera foi desligada.")
            }
        }
    }

    private fun analyzeCapturedVision(question: String, imagePath: String?) {
        val apiKey = SecureApiKeyStore.read(this)
        if (apiKey.isNullOrBlank()) {
            imagePath?.let { File(it).delete() }
            publishSpeech("Ainda não configurei minha chave Groq. Configure a API nas minhas configurações para ativar a análise visual inteligente.")
            setStatus("Configure a API Groq para análise visual inteligente.")
            return
        }
        if (imagePath.isNullOrBlank()) {
            publishSpeech("Não encontrei a foto para analisar. Vamos capturar novamente.")
            return
        }
        val photo = File(imagePath)
        if (!photo.exists()) {
            publishSpeech("Não encontrei a foto temporária. Vamos tentar capturar novamente.")
            return
        }
        val prefs = getSharedPreferences("kurumi_ai_settings", MODE_PRIVATE)
        val visionModel = prefs.getString("vision_model", GroqApiClient.DEFAULT_VISION_MODEL)
            ?: GroqApiClient.DEFAULT_VISION_MODEL
        val reasoningModel = prefs.getString("reasoning_model", GroqApiClient.DEFAULT_REASONING_MODEL)
            ?: GroqApiClient.DEFAULT_REASONING_MODEL
        setStatus("Enviando a foto solicitada para análise visual Groq…")
        visionExecutor.execute {
            val result = try {
                GroqApiClient.analyzeImage(photo, question, apiKey, visionModel, reasoningModel)
            } catch (error: Exception) {
                "Não consegui concluir a análise visual: ${error.localizedMessage ?: "erro desconhecido"}."
            } finally {
                photo.delete()
            }
            val saved = ConversationStore.append(this, "assistant", result)
            runOnUiThread {
                uiState.value = uiState.value.copy(messages = saved, response = result, status = "Análise concluída. A foto temporária foi apagada.")
                say(result)
                if (uiState.value.isWidgetVisible) {
                    startService(Intent(this, WakeWordService::class.java).setAction(WakeWordService.ACTION_RESUME_LISTENING))
                } else if (!continuousListening) ensureMicPermission { startSingleListen() }
            }
        }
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
        getSharedPreferences("kurumi_runtime", MODE_PRIVATE).edit().putBoolean("activity_visible", false).apply()
        pendingVisionImage?.delete()
        pendingVisionImage = null
        stopSingleListen()
        visionExecutor.shutdown()
        chatExecutor.shutdown()
        tts?.stop()
        tts?.shutdown()
        super.onDestroy()
    }

    companion object {
        private const val REQUEST_MICROPHONE = 101
        private const val REQUEST_CONTACTS = 102
        private const val REQUEST_CAMERA = 103
        private const val REQUEST_VISION = 104
    }
}

private data class KurumiUiState(
    val status: String = "Pronta para receber comandos.",
    val heard: String = "—",
    val response: String = "Olá! Sou Kurumi. Como posso ajudar?",
    val isListening: Boolean = false,
    val isWidgetListening: Boolean = false,
    val isWidgetVisible: Boolean = false,
    val isSpeaking: Boolean = false,
    val voiceLevel: Float = 0f,
    val choices: List<PhoneController.Contact> = emptyList(),
    val pendingDial: PhoneController.Contact? = null,
    val messages: List<ConversationTurn> = emptyList(),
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
    startVision: () -> Unit,
    openAiSettings: () -> Unit,
    clearConversation: () -> Unit,
) {
    var wakeEnabled by remember { mutableStateOf(false) }
    var command by remember { mutableStateOf("") }
    val scroll = rememberScrollState()
    val voiceActive = state.isListening || state.isWidgetListening
    val voiceStatusActive = voiceActive || state.isSpeaking

    val background = Color(0xFF090811)
    val panel = Color(0xFF171323)
    val muted = Color(0xFFAAA2BD)
    val lavender = Color(0xFFC3A3FF)
    val cyan = Color(0xFF78DCEB)
    val rose = Color(0xFFFF789B)

    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = lavender,
            secondary = cyan,
            background = background,
            surface = panel,
            onBackground = Color(0xFFF5F0FF),
            onSurface = Color(0xFFF5F0FF),
        ),
    ) {
        Scaffold(containerColor = background) { padding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            listOf(
                                Color(0xFF151027),
                                Color(0xFF0C0B16),
                                Color(0xFF090811),
                            ),
                        ),
                    ),
            ) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .size(280.dp)
                        .background(
                            Brush.radialGradient(
                                listOf(Color(0x334D347A), Color.Transparent),
                            ),
                            CircleShape,
                        ),
                )

                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(padding)
                        .verticalScroll(scroll)
                        .padding(horizontal = 18.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    // Compact system header.
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                "KURUMI // AUTOMATA",
                                color = lavender,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                                letterSpacing = 2.sp,
                            )
                            Text(
                                "PERSONAL ASSISTANT SYSTEM",
                                color = muted,
                                fontSize = 9.sp,
                                letterSpacing = 1.5.sp,
                            )
                        }
                        Surface(
                            color = Color(0xFF211B32),
                            shape = RoundedCornerShape(50),
                            border = BorderStroke(1.dp, Color(0xFF554371)),
                        ) {
                            Text(
                                "v0.5.0",
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                                color = lavender,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }

                    // Main presence panel with the animated avatar.
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        color = Color(0xCC181426),
                        shape = RoundedCornerShape(26.dp),
                        border = BorderStroke(1.dp, Color(0x665D477D)),
                    ) {
                        Box {
                            Box(
                                modifier = Modifier
                                    .align(Alignment.TopEnd)
                                    .size(160.dp)
                                    .background(
                                        Brush.radialGradient(
                                            listOf(Color(0x334E2E79), Color.Transparent),
                                        ),
                                        CircleShape,
                                    ),
                            )
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(16.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Column(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(7.dp),
                                ) {
                                    HudStatusPill(
                                        text = when {
                                            state.isSpeaking -> "KURUMI VOICE OUTPUT"
                                            voiceActive -> "VOICE LINK ACTIVE"
                                            else -> "SYSTEM STANDBY"
                                        },
                                        color = if (state.isSpeaking) rose else if (voiceActive) cyan else lavender,
                                    )
                                    Text(
                                        "Olá, querido.",
                                        color = Color(0xFFB7ADC9),
                                        fontSize = 12.sp,
                                    )
                                    Text(
                                        "Kurumi",
                                        color = Color.White,
                                        fontSize = 29.sp,
                                        fontWeight = FontWeight.Bold,
                                    )
                                    Text(
                                        "Estou aqui. O que deseja?",
                                        color = muted,
                                        fontSize = 11.sp,
                                        lineHeight = 16.sp,
                                    )
                                    Spacer(Modifier.height(2.dp))
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(7.dp)
                                                .background(
                                                    if (voiceActive) cyan else Color(0xFF7A708C),
                                                    CircleShape,
                                                ),
                                        )
                                        Text(
                                            state.status,
                                            color = if (voiceActive) cyan else muted,
                                            fontSize = 10.sp,
                                            lineHeight = 14.sp,
                                            maxLines = 2,
                                        )
                                    }
                                }
                                AndroidView(
                                    factory = { context -> KurumiAvatarView(context) },
                                    modifier = Modifier.size(126.dp),
                                    update = { avatar ->
                                        avatar.setVoiceState(
                                            listening = voiceActive,
                                            speaking = state.isSpeaking,
                                            level = state.voiceLevel,
                                        )
                                    },
                                )
                            }
                        }
                    }

                    HudAudioVisualizer(
                        active = voiceStatusActive,
                        speaking = state.isSpeaking,
                        level = state.voiceLevel,
                        modifier = Modifier.fillMaxWidth(),
                    )

                    // At-a-glance state cards.
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        HudMetricCard(
                            title = "MICROFONE",
                            value = when {
                                state.isSpeaking -> "RESPONDENDO"
                                voiceActive -> "OUVINDO"
                                else -> "EM ESPERA"
                            },
                            detail = if (state.isWidgetListening) "Widget ativo" else if (state.isListening) "Tela principal" else "Toque para iniciar",
                            accent = if (state.isSpeaking) rose else if (voiceActive) cyan else lavender,
                            modifier = Modifier.weight(1f),
                        )
                        HudMetricCard(
                            title = "MINI WIDGET",
                            value = if (state.isWidgetVisible) "CONECTADO" else "DESLIGADO",
                            detail = if (state.isWidgetVisible) "Flutuando sobre apps" else "Disponível na tela",
                            accent = if (state.isWidgetVisible) rose else muted,
                            modifier = Modifier.weight(1f),
                        )
                    }

                    HudSectionTitle("CONTROLE DE VOZ", "Fale com a Kurumi")
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Button(
                            onClick = {
                                if (state.isListening) {
                                    wakeEnabled = false
                                    stopListening()
                                } else {
                                    wakeEnabled = false
                                    setWakeMode(false)
                                    startListening()
                                }
                            },
                            modifier = Modifier.weight(1f).height(54.dp),
                            shape = RoundedCornerShape(16.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = if (state.isListening) Color(0xFF573047) else Color(0xFF60448E),
                                contentColor = Color.White,
                            ),
                        ) {
                            Icon(
                                if (state.isListening) Icons.Default.MicOff else Icons.Default.Mic,
                                contentDescription = null,
                            )
                            Spacer(Modifier.width(7.dp))
                            Text(
                                if (state.isListening) "Parar escuta" else "Começar a ouvir",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                        OutlinedButton(
                            onClick = {
                                wakeEnabled = !wakeEnabled
                                setWakeMode(wakeEnabled)
                            },
                            modifier = Modifier.weight(1f).height(54.dp),
                            shape = RoundedCornerShape(16.dp),
                            border = BorderStroke(1.dp, Color(0xFF65517F)),
                        ) {
                            Icon(
                                if (wakeEnabled) Icons.Default.MicOff else Icons.Default.Mic,
                                contentDescription = null,
                                tint = cyan,
                            )
                            Spacer(Modifier.width(7.dp))
                            Text(
                                if (wakeEnabled) "Desativar chamada" else "Ativação por voz",
                                color = Color(0xFFE8E0F5),
                                fontSize = 11.sp,
                            )
                        }
                    }

                    // Floating widget launcher.
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        color = Color(0xFF171323),
                        shape = RoundedCornerShape(18.dp),
                        border = BorderStroke(1.dp, Color(0x554E4166)),
                    ) {
                        Row(
                            modifier = Modifier.padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Surface(
                                color = Color(0xFF2A203E),
                                shape = RoundedCornerShape(13.dp),
                            ) {
                                Text(
                                    "K",
                                    modifier = Modifier.padding(horizontal = 15.dp, vertical = 11.dp),
                                    color = lavender,
                                    fontSize = 20.sp,
                                    fontWeight = FontWeight.Bold,
                                )
                            }
                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                Text("Presença flutuante", color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                                Text(
                                    if (state.isWidgetVisible) {
                                        if (state.isWidgetListening) "Kurumi está ouvindo por cima dos aplicativos."
                                        else "Bolinha ativa · escuta pausada."
                                    } else "Acesse a Kurumi sem sair do aplicativo atual.",
                                    color = muted,
                                    fontSize = 10.sp,
                                    lineHeight = 14.sp,
                                )
                            }
                            OutlinedButton(
                                onClick = { if (state.isWidgetVisible) disableWidget() else enableWidget() },
                                shape = RoundedCornerShape(13.dp),
                                border = BorderStroke(1.dp, if (state.isWidgetVisible) rose else lavender),
                            ) {
                                Text(
                                    if (state.isWidgetVisible) "Desligar" else "Ativar",
                                    color = if (state.isWidgetVisible) rose else lavender,
                                    fontSize = 11.sp,
                                )
                            }
                        }
                    }

                    HudSectionTitle("CONFIGURAÇÕES", "Inteligência artificial")
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        color = Color(0xFF171323),
                        shape = RoundedCornerShape(18.dp),
                        border = BorderStroke(1.dp, Color(0x665D477D)),
                    ) {
                        Row(
                            modifier = Modifier.padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text("GROQ · MODELOS DE TESTE", color = lavender, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                                Text(
                                    if (SecureApiKeyStore.hasKey(LocalContext.current)) "Chave de API configurada neste aparelho."
                                    else "Configure sua chave e escolha os modelos.",
                                    color = muted, fontSize = 10.sp, lineHeight = 14.sp,
                                )
                            }
                            OutlinedButton(onClick = openAiSettings, shape = RoundedCornerShape(13.dp)) {
                                Text("Configurar", color = cyan, fontSize = 11.sp)
                            }
                        }
                    }

                    HudSectionTitle("VISÃO", "Observação sob seu comando")
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        color = Color(0xFF171323),
                        shape = RoundedCornerShape(18.dp),
                        border = BorderStroke(1.dp, Color(0x665D477D)),
                    ) {
                        Row(
                            modifier = Modifier.padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text("CÂMERA DESLIGADA POR PADRÃO", color = lavender, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                                Text("Peça para observar ao redor. A câmera fecha após cada análise.", color = muted, fontSize = 10.sp, lineHeight = 14.sp)
                            }
                            OutlinedButton(onClick = startVision, shape = RoundedCornerShape(13.dp)) {
                                Text("Observar", color = cyan, fontSize = 11.sp)
                            }
                        }
                    }

                    HudSectionTitle("CONVERSA", "Fale com a Kurumi")
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        color = Color(0xCC171323),
                        shape = RoundedCornerShape(22.dp),
                        border = BorderStroke(1.dp, Color(0x665D477D)),
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                    Text("KURUMI CHAT", color = lavender, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.3.sp)
                                    Text("A conversa continua de onde parou.", color = muted, fontSize = 10.sp)
                                }
                                OutlinedButton(
                                    onClick = clearConversation,
                                    shape = RoundedCornerShape(12.dp),
                                    border = BorderStroke(1.dp, Color(0xFF55456F)),
                                ) { Text("Limpar", color = rose, fontSize = 10.sp) }
                            }
                            if (state.messages.isEmpty()) {
                                Surface(
                                    modifier = Modifier.fillMaxWidth(),
                                    color = Color(0xFF211B30),
                                    shape = RoundedCornerShape(16.dp),
                                ) {
                                    Text(
                                        "Ara ara… Estava esperando você. Pode conversar comigo normalmente, querido.",
                                        modifier = Modifier.padding(13.dp),
                                        color = Color(0xFFE5DDF2),
                                        fontSize = 13.sp,
                                        lineHeight = 19.sp,
                                    )
                                }
                            } else {
                                state.messages.takeLast(12).forEach { message ->
                                    val isUser = message.role == "user"
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = if (isUser) Arrangement.End else Arrangement.Start,
                                    ) {
                                        Surface(
                                            modifier = Modifier.fillMaxWidth(0.88f),
                                            color = if (isUser) Color(0xFF34294A) else Color(0xFF211B30),
                                            shape = RoundedCornerShape(
                                                topStart = 17.dp, topEnd = 17.dp,
                                                bottomEnd = if (isUser) 5.dp else 17.dp,
                                                bottomStart = if (isUser) 17.dp else 5.dp,
                                            ),
                                        ) {
                                            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                                Text(if (isUser) "VOCÊ" else "KURUMI", color = if (isUser) cyan else lavender, fontSize = 9.sp, fontWeight = FontWeight.Bold)
                                                Text(message.content, color = Color(0xFFF0EAF8), fontSize = 13.sp, lineHeight = 19.sp)
                                            }
                                        }
                                    }
                                }
                            }
                            OutlinedTextField(
                                value = command,
                                onValueChange = { command = it },
                                modifier = Modifier.fillMaxWidth(),
                                label = { Text("Converse comigo…") },
                                placeholder = { Text("Pode perguntar ou contar alguma coisa") },
                                minLines = 1,
                                maxLines = 4,
                                shape = RoundedCornerShape(16.dp),
                            )
                            Button(
                                onClick = {
                                    val current = command.trim()
                                    if (current.isNotEmpty()) {
                                        executeCommand(current)
                                        command = ""
                                    }
                                },
                                modifier = Modifier.fillMaxWidth().height(48.dp),
                                enabled = command.isNotBlank(),
                                shape = RoundedCornerShape(14.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF60448E)),
                            ) {
                                Icon(Icons.Default.Mic, contentDescription = null)
                                Spacer(Modifier.width(8.dp))
                                Text("Enviar mensagem", fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
                            }
                            Text(
                                "A conversa é mantida neste aparelho. Use o microfone ou escreva aqui.",
                                color = muted,
                                fontSize = 10.sp,
                                lineHeight = 14.sp,
                            )
                        }
                    }

                    HudSectionTitle("PRESENÇA", "Widget flutuante")
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        color = Color(0xFF171323),
                        shape = RoundedCornerShape(18.dp),
                        border = BorderStroke(1.dp, Color(0x554E4166)),
                    ) {
                        Row(
                            modifier = Modifier.padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            AndroidView(
                                factory = { context -> KurumiAvatarView(context) },
                                modifier = Modifier.size(54.dp),
                                update = { it.setVoiceState(voiceActive, state.isSpeaking, state.voiceLevel) },
                            )
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                Text("Kurumi sempre por perto", color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                                Text(if (state.isWidgetVisible) "Bolinha conectada" else "Ative para conversar por cima de outros apps", color = muted, fontSize = 10.sp)
                            }
                            OutlinedButton(
                                onClick = { if (state.isWidgetVisible) disableWidget() else enableWidget() },
                                shape = RoundedCornerShape(13.dp),
                            ) { Text(if (state.isWidgetVisible) "Desligar" else "Ativar", color = cyan, fontSize = 11.sp) }
                        }
                    }

                    HudSectionTitle("INTELIGÊNCIA", "Visão e modelos")
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        color = Color(0xFF171323),
                        shape = RoundedCornerShape(18.dp),
                        border = BorderStroke(1.dp, Color(0x665D477D)),
                    ) {
                        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text("GROQ · QWEN VISION · GPT-OSS", color = lavender, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                            Text(
                                if (SecureApiKeyStore.hasKey(LocalContext.current)) "API configurada neste aparelho."
                                else "Configure a chave Groq para conversar com a IA.",
                                color = muted, fontSize = 10.sp,
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(onClick = openAiSettings, modifier = Modifier.weight(1f), shape = RoundedCornerShape(12.dp)) {
                                    Text("Configurar IA", color = cyan, fontSize = 11.sp)
                                }
                                OutlinedButton(onClick = startVision, modifier = Modifier.weight(1f), shape = RoundedCornerShape(12.dp)) {
                                    Text("Abrir câmera", color = cyan, fontSize = 11.sp)
                                }
                            }
                        }
                    }

                    if (state.choices.isNotEmpty()) {
                        HudSectionTitle("AGENDA", "Escolha um contato")
                        Text(
                            "Encontrei mais de uma opção. Escolha com cuidado.",
                            color = muted,
                            fontSize = 11.sp,
                        )
                        state.choices.forEachIndexed { index, contact ->
                            OutlinedButton(
                                onClick = { pickChoice(index) },
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(14.dp),
                                border = BorderStroke(1.dp, Color(0xFF55456F)),
                            ) {
                                Column(Modifier.fillMaxWidth()) {
                                    Text(
                                        "${index + 1}. ${contact.name}",
                                        color = Color.White,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                    Text(
                                        "${contact.label.ifBlank { "Telefone" }} · ${contact.number}",
                                        color = muted,
                                        fontSize = 11.sp,
                                    )
                                }
                            }
                        }
                    }

                    state.pendingDial?.let { contact ->
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            color = Color(0xFF241725),
                            shape = RoundedCornerShape(20.dp),
                            border = BorderStroke(1.dp, Color(0xFF90516C)),
                        ) {
                            Column(Modifier.padding(15.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                HudSectionTitle("CONFIRMAÇÃO", "Abrir discador?")
                                Text(
                                    "${contact.name} · ${contact.label.ifBlank { "Telefone" }}",
                                    color = Color.White,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Text(contact.number, color = rose, fontSize = 14.sp)
                                Text(
                                    "A ligação só começa se você tocar em ligar no aplicativo Telefone.",
                                    color = muted,
                                    fontSize = 10.sp,
                                    lineHeight = 15.sp,
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                                    Button(
                                        onClick = confirmDial,
                                        modifier = Modifier.weight(1f),
                                        shape = RoundedCornerShape(12.dp),
                                    ) { Text("Abrir discador", fontSize = 11.sp) }
                                    OutlinedButton(
                                        onClick = cancelDial,
                                        modifier = Modifier.weight(1f),
                                        shape = RoundedCornerShape(12.dp),
                                    ) { Text("Cancelar", fontSize = 11.sp) }
                                }
                            }
                        }
                    }

                    Text(
                        "KURUMI CORE  ·  VOICE INTERFACE  ·  ANDROID",
                        modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                        color = Color(0xFF6F687D),
                        fontSize = 9.sp,
                        textAlign = TextAlign.Center,
                        letterSpacing = 1.2.sp,
                    )

                    OutlinedButton(
                        onClick = {
                            wakeEnabled = false
                            stopListening()
                        },
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(1.dp, Color(0xFF573D50)),
                    ) {
                        Text("Desativar toda a escuta", color = rose, fontSize = 11.sp)
                    }
                }
            }
        }
    }
}

@Composable
private fun HudAudioVisualizer(
    active: Boolean,
    speaking: Boolean,
    level: Float,
    modifier: Modifier = Modifier,
) {
    val animatedLevel by androidx.compose.animation.core.animateFloatAsState(
        targetValue = level.coerceIn(0f, 1f),
        animationSpec = androidx.compose.animation.core.tween(durationMillis = 90),
        label = "kurumi-audio-level",
    )
    val waveTransition = androidx.compose.animation.core.rememberInfiniteTransition(label = "kurumi-wave-motion")
    val wavePhase by waveTransition.animateFloat(
        initialValue = 0f,
        targetValue = (2f * kotlin.math.PI).toFloat(),
        animationSpec = androidx.compose.animation.core.infiniteRepeatable(
            animation = androidx.compose.animation.core.tween(durationMillis = 1100),
            repeatMode = androidx.compose.animation.core.RepeatMode.Restart,
        ),
        label = "kurumi-wave-phase",
    )
    val accent = if (speaking) Color(0xFFFF789B) else Color(0xFF78DCEB)
    Surface(
        modifier = modifier,
        color = Color(0xFF171323),
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, accent.copy(alpha = if (active) 0.42f else 0.18f)),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 13.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "VOICE WAVEFORM",
                    color = Color(0xFFAAA2BD),
                    fontSize = 8.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.4.sp,
                )
                Text(
                    when {
                        speaking -> "SAÍDA DE ÁUDIO"
                        active -> "CAPTANDO ÁUDIO"
                        else -> "SEM ATIVIDADE"
                    },
                    color = if (active) accent else Color(0xFF777083),
                    fontSize = 8.sp,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 0.7.sp,
                )
            }
            androidx.compose.foundation.Canvas(
                modifier = Modifier.fillMaxWidth().height(34.dp),
            ) {
                val count =  thirtyOne
                val gap = 3.dp.toPx()
                val barWidth = (size.width - gap * (count - 1)) / count
                val center = (count - 1) / 2f
                repeat(count) { index ->
                    val indexFloat = index.toFloat()
                    val spread = 1f - kotlin.math.abs(indexFloat - center) / (center + 1f)
                    val phase = indexFloat * 0.67f + animatedLevel * 2.4f + wavePhase * 2.1f
                    val wave = 0.25f + 0.75f * kotlin.math.abs(kotlin.math.sin(phase.toDouble()).toFloat())
                    val base = if (active) 0.12f else 0.055f
                    val amplitude = if (active) 0.20f + animatedLevel * 0.78f else 0.13f
                    val barHeight = size.height * (base + amplitude * wave * (0.35f + spread * 0.65f))
                    val left = indexFloat * (barWidth + gap)
                    drawRoundRect(
                        color = accent.copy(alpha = if (active) 0.48f + animatedLevel * 0.48f else 0.22f),
                        topLeft = androidx.compose.ui.geometry.Offset(left, (size.height - barHeight) / 2f),
                        size = androidx.compose.ui.geometry.Size(barWidth, barHeight),
                        cornerRadius = androidx.compose.ui.geometry.CornerRadius(barWidth / 2f),
                    )
                }
            }
        }
    }
}

private const val thirtyOne = 31

@Composable
private fun HudStatusPill(text: String, color: Color) {
    Surface(
        color = color.copy(alpha = 0.10f),
        shape = RoundedCornerShape(50),
        border = BorderStroke(1.dp, color.copy(alpha = 0.45f)),
    ) {
        Text(
            text,
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
            color = color,
            fontSize = 8.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 1.sp,
        )
    }
}

@Composable
private fun HudMetricCard(
    title: String,
    value: String,
    detail: String,
    accent: Color,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier,
        color = Color(0xFF171323),
        shape = RoundedCornerShape(17.dp),
        border = BorderStroke(1.dp, accent.copy(alpha = 0.30f)),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Text(
                title,
                color = Color(0xFF9D94AE),
                fontSize = 8.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 1.2.sp,
            )
            Text(
                value,
                color = accent,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
            )
            Text(
                detail,
                color = Color(0xFFB0A8BF),
                fontSize = 9.sp,
                lineHeight = 12.sp,
            )
        }
    }
}

@Composable
private fun HudSectionTitle(eyebrow: String, title: String) {
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(
            eyebrow,
            color = Color(0xFF9D87C0),
            fontSize = 8.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 1.8.sp,
        )
        Text(
            title,
            color = Color(0xFFF0EAF8),
            fontSize = 16.sp,
            fontWeight = FontWeight.SemiBold,
        )
    }
}
