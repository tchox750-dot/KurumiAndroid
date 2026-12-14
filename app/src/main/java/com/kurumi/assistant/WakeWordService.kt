package com.kurumi.assistant

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.speech.tts.TextToSpeech
import java.util.concurrent.Executors
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.core.app.NotificationCompat
import java.util.Locale

/**
 * First background-listening implementation.
 * SpeechRecognizer is restarted after each utterance; it is not a dedicated
 * low-power hotword engine and may be interrupted by the device/vendor.
 */
class WakeWordService : Service() {
    private var recognizer: SpeechRecognizer? = null
    private val handler = Handler(Looper.getMainLooper())
    private var active = false
    private var foregroundStarted = false
    private var restarting = false
    private var awaitingCommand = false
    private var widgetConversationMode = false
    private var pausedForTts = false
    private var consecutiveErrors = 0
    private val chatExecutor = Executors.newSingleThreadExecutor()
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var speaking = false
    private var chatBusy = false
    private val voicePreferences by lazy { getSharedPreferences("kurumi_voice_state", MODE_PRIVATE) }
    private val clearAwaitingCommand = Runnable {
        if (awaitingCommand) {
            awaitingCommand = false
            updateNotification("Aguardando a palavra de ativação Kurumi.")
        }
    }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        tts = TextToSpeech(this) { status ->
            ttsReady = status == TextToSpeech.SUCCESS
            if (ttsReady) tts?.setLanguage(Locale("pt", "BR"))
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                voicePreferences.edit().putBoolean(KEY_WANTS_LISTENING, false).apply()
                stopListening()
                if (foregroundStarted) stopForeground(STOP_FOREGROUND_REMOVE)
                foregroundStarted = false
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_WIDGET_IDLE -> {
                voicePreferences.edit().putBoolean(KEY_WANTS_LISTENING, false).apply()
                startWidgetIdle()
            }
            ACTION_RESUME_LISTENING -> {
                widgetConversationMode = true
                awaitingCommand = false
                voicePreferences.edit().putBoolean(KEY_WANTS_LISTENING, true).apply()
                startListening()
            }
            ACTION_SKIP_SPEECH -> {
                tts?.stop()
                speaking = false
                pausedForTts = false
                publishSpeechState(false)
                if (voicePreferences.getBoolean(KEY_WANTS_LISTENING, false)) scheduleRestart(250)
            }
            ACTION_PAUSE_FOR_TTS -> {
                pausedForTts = true
                stopRecognizerOnly()
                publishListeningState(false)
            }
            ACTION_RESUME_AFTER_TTS -> {
                pausedForTts = false
                if (voicePreferences.getBoolean(KEY_WANTS_LISTENING, false)) {
                    active = true
                    scheduleRestart(300)
                }
            }
            ACTION_PAUSE_LISTENING -> {
                widgetConversationMode = false
                voicePreferences.edit().putBoolean(KEY_WANTS_LISTENING, false).apply()
                stopListening()
                updateNotification("Widget da Kurumi ativo. Escuta pausada.")
            }
            ACTION_START -> {
                widgetConversationMode = false
                awaitingCommand = false
                voicePreferences.edit().putBoolean(KEY_WANTS_LISTENING, true).apply()
                startListening()
            }
            null -> {
                // On a sticky restart, preserve the user's last selected state.
                // In particular, do not reactivate the microphone after a pause.
                if (voicePreferences.getBoolean(KEY_WANTS_LISTENING, false)) startListening()
                else startWidgetIdle()
            }
        }
        return START_STICKY
    }

    private fun ensureForeground() {
        if (foregroundStarted) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                buildNotification("Preparando reconhecimento de voz…"),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE,
            )
        } else {
            startForeground(NOTIFICATION_ID, buildNotification("Preparando reconhecimento de voz…"))
        }
        foregroundStarted = true
    }

    private fun startWidgetIdle() {
        try {
            // Start this service while MainActivity is visible. The floating widget
            // can then pause/resume recognition without creating a new microphone FGS.
            ensureForeground()
            stopListening()
            updateNotification("Widget da Kurumi pronto. Toque na bolinha para ouvir.")
        } catch (_: Exception) {
            publishListeningState(false)
            updateNotification("Não consegui preparar a escuta. Abra a Kurumi e tente novamente.")
            stopSelf()
        }
    }

    private fun startListening() {
        if (active) return
        try {
            ensureForeground()
        } catch (_: Exception) {
            active = false
            publishListeningState(false)
            stopSelf()
            return
        }
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            updateNotification("Reconhecimento de voz indisponível neste aparelho.")
            publishListeningState(false)
            stopSelf()
            return
        }
        active = true
        publishListeningState(true)
        listenOnce()
    }

    private fun publishListeningState(listening: Boolean, voiceLevel: Float = 0f) {
        sendBroadcast(
            Intent(ACTION_STATUS)
                .setPackage(packageName)
                .putExtra(EXTRA_LISTENING, listening)
                .putExtra(EXTRA_VOICE_LEVEL, voiceLevel.coerceIn(0f, 1f)),
        )
    }

    private fun listenOnce() {
        if (!active || restarting || pausedForTts) return
        destroyRecognizer()
        val current = try {
            SpeechRecognizer.createSpeechRecognizer(this)
        } catch (_: Exception) {
            scheduleRestart(1800)
            return
        }
        recognizer = current
        current.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {
                consecutiveErrors = 0
                publishListeningState(true)
                updateNotification("Kurumi está ouvindo a palavra de ativação.")
            }
            override fun onBeginningOfSpeech() {
                publishListeningState(true, 0.12f)
            }
            override fun onRmsChanged(rmsdB: Float) {
                val level = ((rmsdB + 2f) / 12f).coerceIn(0f, 1f)
                publishListeningState(true, level)
            }
            override fun onBufferReceived(buffer: ByteArray?) { }
            override fun onEndOfSpeech() { }
            override fun onError(error: Int) {
                if (error == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS) {
                    updateNotification("A permissão do microfone foi revogada. Reative a escuta pela Kurumi.")
                    stopListening()
                    if (foregroundStarted) stopForeground(STOP_FOREGROUND_REMOVE)
                    foregroundStarted = false
                    stopSelf()
                    return
                }
                consecutiveErrors += 1
                val message = when (error) {
                    SpeechRecognizer.ERROR_NO_MATCH,
                    SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "Não ouvi uma frase completa."
                    SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "O serviço de voz ficou ocupado."
                    SpeechRecognizer.ERROR_NETWORK,
                    SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "A conexão do serviço de voz falhou."
                    SpeechRecognizer.ERROR_TOO_MANY_REQUESTS -> "O serviço de voz limitou as tentativas."
                    else -> "Falha no reconhecimento (código $error)."
                }
                val delay = when (error) {
                    SpeechRecognizer.ERROR_NO_MATCH,
                    SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> 700L
                    SpeechRecognizer.ERROR_RECOGNIZER_BUSY,
                    SpeechRecognizer.ERROR_TOO_MANY_REQUESTS -> 2500L
                    else -> (1000L * consecutiveErrors).coerceAtMost(5000L)
                }
                updateNotification("$message Vou tentar novamente.")
                scheduleRestart(delay)
            }
            override fun onResults(results: Bundle?) {
                consecutiveErrors = 0
                val phrase = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull().orEmpty()
                handlePhrase(phrase)
                if (!speaking && !chatBusy) scheduleRestart(450)
            }
            override fun onPartialResults(partialResults: Bundle?) { }
            override fun onEvent(eventType: Int, params: Bundle?) { }
        })

        val speechIntent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "pt-BR")
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "pt-BR")
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 2200L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 1400L)
        }
        try {
            current.startListening(speechIntent)
        } catch (_: Exception) {
            scheduleRestart(1500)
        }
    }

    private fun handlePhrase(raw: String) {
        if (raw.isBlank()) return
        val normalized = raw.trim()
        val lower = normalized.lowercase(Locale("pt", "BR"))
        // Speech-to-text can occasionally render the name as "Curumi" or "Kurume".
        val wakeMatch = Regex("\\b(kurumi|curumi|kurume|kurumy)\\b", RegexOption.IGNORE_CASE)
            .find(lower)
        val command = when {
            widgetConversationMode -> normalized
            wakeMatch != null -> normalized.substring(wakeMatch.range.last + 1)
                .trim(' ', ',', '.', '!', '?', ':')
            awaitingCommand -> normalized
            else -> return
        }
        awaitingCommand = command.isBlank()
        if (awaitingCommand) {
            handler.removeCallbacks(clearAwaitingCommand)
            handler.postDelayed(clearAwaitingCommand, 8_000L)
        } else {
            handler.removeCallbacks(clearAwaitingCommand)
        }
        if (command.isBlank()) {
            updateNotification("Kurumi foi chamada. Diga o que deseja.")
            return
        }
        val normalizedCommand = command.lowercase(Locale.ROOT)
        val needsCameraUi = listOf("camera", "câmera", "observe", "observa", "o que você vê", "o que voce ve", "olhe ao redor")
            .any { normalizedCommand.contains(it) }
        if (needsCameraUi) {
            sendBroadcast(
                Intent(ACTION_WAKE_EVENT).setPackage(packageName)
                    .putExtra(EXTRA_RECOGNIZED_PHRASE, normalized)
                    .putExtra(EXTRA_COMMAND, command)
                    .putExtra(EXTRA_EXECUTED_BACKGROUND, false),
            )
            return
        }
        val action = CommandEngine(this).parse(command)
        if (action is CommandEngine.Action.Unknown) {
            handleChatInBackground(command)
            return
        }
        val executedInBackground = handleSafeBackgroundCommand(command)
        val broadcast = Intent(ACTION_WAKE_EVENT).setPackage(packageName)
            .putExtra(EXTRA_RECOGNIZED_PHRASE, normalized)
            .putExtra(EXTRA_COMMAND, command)
            .putExtra(EXTRA_EXECUTED_BACKGROUND, executedInBackground)
        sendBroadcast(broadcast)

        when {
            command.isBlank() -> updateNotification("Kurumi foi chamada. Diga o comando na próxima frase.")
            executedInBackground -> updateNotification("Comando executado: $command")
            else -> updateNotification("Comando reconhecido. Abra Kurumi para concluir: $command")
        }
    }

    private fun handleChatInBackground(text: String) {
        if (chatBusy) { updateNotification("Ainda estou preparando minha resposta. Um instante…"); return }
        val apiKey = SecureApiKeyStore.read(this)
        if (apiKey.isNullOrBlank()) { speak("Configure sua chave Groq nas configurações para conversarmos."); return }
        chatBusy = true
        KurumiMemoryStore.observeUserMessage(this, text)
        val adaptiveContext = KurumiMemoryStore.promptContext(this)
        val history = ConversationStore.read(this)
        ConversationStore.append(this, "user", text)
        updateNotification("Kurumi está pensando…")
        val prefs = getSharedPreferences("kurumi_ai_settings", MODE_PRIVATE)
        val model = prefs.getString("reasoning_model", GroqApiClient.DEFAULT_REASONING_MODEL) ?: GroqApiClient.DEFAULT_REASONING_MODEL
        chatExecutor.execute {
            val answer = try { GroqApiClient.chat(text, history, apiKey, model, adaptiveContext) }
                catch (error: Exception) { "Não consegui responder agora. ${error.localizedMessage ?: "Tente novamente em instantes."}" }
            ConversationStore.append(this, "assistant", answer)
            handler.post { chatBusy = false; updateNotification("Kurumi respondeu. Pode continuar conversando."); speak(answer) }
        }
    }

    private fun speak(text: String) {
        val safe = text.replace(Regex("[*_~|]"), " ").replace(Regex("\\s*/\\s*"), ", ").replace(Regex("\\s+"), " ").trim()
        if (safe.isBlank() || !ttsReady) { if (voicePreferences.getBoolean(KEY_WANTS_LISTENING, false)) scheduleRestart(500); return }
        pausedForTts = true; stopRecognizerOnly(); speaking = true; publishSpeechState(true)
        val id = "kurumi_bg_${System.currentTimeMillis()}"
        tts?.setOnUtteranceProgressListener(object : android.speech.tts.UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) { }
            override fun onDone(utteranceId: String?) { resumeAfterSpeech() }
            @Deprecated("Deprecated by Android") override fun onError(utteranceId: String?) { resumeAfterSpeech() }
            override fun onError(utteranceId: String?, errorCode: Int) { resumeAfterSpeech() }
        })
        if (tts?.speak(safe, TextToSpeech.QUEUE_FLUSH, null, id) == TextToSpeech.ERROR) resumeAfterSpeech()
    }

    private fun resumeAfterSpeech() { handler.post { speaking = false; pausedForTts = false; publishSpeechState(false); if (voicePreferences.getBoolean(KEY_WANTS_LISTENING, false)) scheduleRestart(450) } }

    private fun publishSpeechState(isSpeaking: Boolean) {
        sendBroadcast(Intent(KurumiBubbleService.ACTION_SPEECH_STATE).setPackage(packageName).putExtra(KurumiBubbleService.EXTRA_SPEAKING, isSpeaking))
    }
    /** Executes only actions permitted while the service is in the background. */
    private fun handleSafeBackgroundCommand(raw: String): Boolean {
        val result = CommandEngine(this).execute(raw, allowActivityLaunch = false)
        if (result.executed) updateNotification(result.message)
        else if (result.requiresForeground) updateNotification(result.message)
        return result.executed
    }

    private fun scheduleRestart(delayMs: Long) {
        if (!active || restarting) return
        restarting = true
        handler.postDelayed({
            restarting = false
            if (active) listenOnce()
        }, delayMs)
    }

    private fun stopRecognizerOnly() {
        restarting = false
        handler.removeCallbacksAndMessages(null)
        destroyRecognizer()
    }

    private fun destroyRecognizer() {
        try {
            recognizer?.cancel()
            recognizer?.destroy()
        } catch (_: Exception) { }
        recognizer = null
    }

    private fun stopListening() {
        active = false
        restarting = false
        awaitingCommand = false
        handler.removeCallbacksAndMessages(null)
        destroyRecognizer()
        publishListeningState(false)
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Kurumi — ativação por voz",
                NotificationManager.IMPORTANCE_LOW
            ).apply { description = "Indica quando a escuta por voz da Kurumi está ativa." }
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    private fun buildNotification(message: String): Notification {
        val openApp = PendingIntent.getActivity(
            this, 1, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val pauseListening = PendingIntent.getService(
            this, 2, Intent(this, WakeWordService::class.java).setAction(ACTION_PAUSE_LISTENING),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("Kurumi está ativa")
            .setContentText(message)
            .setContentIntent(openApp)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(android.R.drawable.ic_media_pause, "Pausar escuta", pauseListening)
            .build()
    }

    private fun updateNotification(message: String) {
        val manager = getSystemService(NotificationManager::class.java)
        manager.notify(NOTIFICATION_ID, buildNotification(message))
    }

    override fun onDestroy() {
        stopListening()
        chatExecutor.shutdown()
        tts?.stop()
        tts?.shutdown()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val ACTION_START = "com.kurumi.assistant.action.START_WAKE"
        const val ACTION_STOP = "com.kurumi.assistant.action.STOP_WAKE"
        const val ACTION_WIDGET_IDLE = "com.kurumi.assistant.action.WIDGET_IDLE"
        const val ACTION_RESUME_LISTENING = "com.kurumi.assistant.action.RESUME_LISTENING"
        const val ACTION_PAUSE_LISTENING = "com.kurumi.assistant.action.PAUSE_LISTENING"
        const val ACTION_PAUSE_FOR_TTS = "com.kurumi.assistant.action.PAUSE_FOR_TTS"
        const val ACTION_RESUME_AFTER_TTS = "com.kurumi.assistant.action.RESUME_AFTER_TTS"
        const val ACTION_SKIP_SPEECH = "com.kurumi.assistant.action.SKIP_SPEECH"
        const val ACTION_STATUS = "com.kurumi.assistant.action.VOICE_STATUS"
        const val EXTRA_LISTENING = "listening"
        const val EXTRA_VOICE_LEVEL = "voice_level"
        const val ACTION_WAKE_EVENT = "com.kurumi.assistant.action.WAKE_EVENT"
        const val EXTRA_RECOGNIZED_PHRASE = "recognized_phrase"
        const val EXTRA_COMMAND = "command"
        const val EXTRA_EXECUTED_BACKGROUND = "executed_background"
        private const val CHANNEL_ID = "kurumi_voice_activation"
        private const val NOTIFICATION_ID = 4101
        private const val KEY_WANTS_LISTENING = "wants_listening"
    }
}
