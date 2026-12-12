package com.kurumi.assistant

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import androidx.core.app.NotificationCompat

/**
 * Reads only content already exposed by Android notifications.
 * The configured ASK mode never speaks automatically: it posts a discreet
 * Kurumi alert and waits for the user to tap "Open Kurumi" before reading.
 */
class NotificationInboxService : NotificationListenerService() {

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        if (sbn.packageName == packageName) return
        val extras = sbn.notification.extras ?: return
        val title = extras.getCharSequence(NotificationCompat.EXTRA_TITLE)?.toString()
            ?.takeIf { it.isNotBlank() } ?: return
        val text = extractText(extras).takeIf { it.isNotBlank() } ?: return

        val isWhatsApp = sbn.packageName == WHATSAPP_PACKAGE ||
            sbn.packageName == WHATSAPP_BUSINESS_PACKAGE
        val isMessage = isWhatsApp ||
            sbn.notification.category == android.app.Notification.CATEGORY_MESSAGE ||
            extras.containsKey(android.app.Notification.EXTRA_MESSAGES)
        if (!isMessage) return

        val appLabel = when (sbn.packageName) {
            WHATSAPP_PACKAGE -> "WhatsApp"
            WHATSAPP_BUSINESS_PACKAGE -> "WhatsApp Business"
            else -> sbn.packageName.substringAfterLast('.')
        }
        val preview = text.take(MAX_PREVIEW)
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
            .putString(KEY_SENDER, title)
            .putString(KEY_TEXT, preview)
            .putString(KEY_APP, appLabel)
            .putLong(KEY_TIME, sbn.postTime)
            .apply()

        sendBroadcast(
            Intent(ACTION_MESSAGE_RECEIVED).setPackage(packageName)
                .putExtra(EXTRA_SENDER, title)
                .putExtra(EXTRA_TEXT, preview)
                .putExtra(EXTRA_APP, appLabel),
        )
        showAskNotification(appLabel, title)
    }

    private fun extractText(extras: Bundle): String {
        val direct = extras.getCharSequence(android.app.Notification.EXTRA_BIG_TEXT)
            ?: extras.getCharSequence(android.app.Notification.EXTRA_TEXT)
        if (!direct.isNullOrBlank()) return direct.toString()
        val lines = extras.getCharSequenceArray(android.app.Notification.EXTRA_TEXT_LINES)
        if (!lines.isNullOrEmpty()) return lines.joinToString(". ") { it.toString() }
        val messages = extras.getParcelableArray(android.app.Notification.EXTRA_MESSAGES)
        if (!messages.isNullOrEmpty()) {
            val last = messages.lastOrNull() as? Bundle
            return last?.getCharSequence("text")?.toString().orEmpty()
        }
        return ""
    }

    private fun showAskNotification(app: String, sender: String) {
        val manager = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Kurumi — mensagens recebidas", NotificationManager.IMPORTANCE_DEFAULT)
                    .apply { description = "Pergunta se você deseja ouvir uma mensagem recebida." },
            )
        }
        val open = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra(EXTRA_OPEN_NOTIFICATION, true)
        }
        val pending = PendingIntent.getActivity(
            this, 4102, open, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle("Kurumi encontrou uma mensagem")
            .setContentText("$app · $sender. Quer que eu leia?")
            .setStyle(NotificationCompat.BigTextStyle().bigText("$app · $sender. Abra a Kurumi para ouvir a mensagem."))
            .setContentIntent(pending)
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .build()
        manager.notify(MESSAGE_NOTIFICATION_ID, notification)
    }

    companion object {
        const val ACTION_MESSAGE_RECEIVED = "com.kurumi.assistant.action.MESSAGE_RECEIVED"
        const val EXTRA_SENDER = "message_sender"
        const val EXTRA_TEXT = "message_text"
        const val EXTRA_APP = "message_app"
        const val EXTRA_OPEN_NOTIFICATION = "open_message_notification"
        const val PREFS = "kurumi_notification_inbox"
        const val KEY_SENDER = "sender"
        const val KEY_TEXT = "text"
        const val KEY_APP = "app"
        const val KEY_TIME = "time"
        private const val WHATSAPP_PACKAGE = "com.whatsapp"
        private const val WHATSAPP_BUSINESS_PACKAGE = "com.whatsapp.w4b"
        private const val CHANNEL_ID = "kurumi_message_prompts"
        private const val MESSAGE_NOTIFICATION_ID = 4102
        private const val MAX_PREVIEW = 1200
    }
}
