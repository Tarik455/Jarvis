package com.tarik.ultron.voice

import android.app.KeyguardManager
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.speech.tts.TextToSpeech
import com.tarik.ultron.gemma.UltronGemmaRuntime
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import android.content.Intent
import android.os.Bundle
import java.util.Locale

class UltronNotificationListenerService : NotificationListenerService() {
  companion object {
    const val ACTION_NOTIFICATION = "com.tarik.ultron.NOTIFICATION"
    private const val PREFS = "ultron_notification_prefs"
    private const val HISTORY = "recent_notifications"
    private const val MAX_HISTORY = 20
    private val sensitive = Regex("(?i)(one[- ]?time|verification|verify|code|passcode|password|şifre|doğrulama kodu|tek kullanımlık|otp|banka|bankacılık|güvenlik kodu)")
  }

  private var tts: TextToSpeech? = null
  private var ttsReady = false
  private var lastSpokenKey = ""
  private val summaryScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

  override fun onCreate() {
    super.onCreate()
    tts = TextToSpeech(applicationContext) { status ->
      ttsReady = status == TextToSpeech.SUCCESS
      if (ttsReady) {
        tts?.language = Locale("tr", "TR")
        applyUltronVoice()
      }
    }
  }

  override fun onNotificationPosted(sbn: StatusBarNotification) {
    if (sbn.packageName == packageName) return
    val extras = sbn.notification.extras ?: Bundle.EMPTY
    val title = extras.getCharSequence("android.title")?.toString()?.trim().orEmpty()
    val text = (extras.getCharSequence("android.bigText") ?: extras.getCharSequence("android.text"))?.toString()?.trim().orEmpty()
    if (title.isBlank() && text.isBlank()) return
    val appLabel = appLabel(sbn.packageName)
    val event = Intent(ACTION_NOTIFICATION).setPackage(packageName)
      .putExtra("app", appLabel)
      .putExtra("title", title)
      .putExtra("text", text)
      .putExtra("packageName", sbn.packageName)
    sendBroadcast(event)

    val prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
    val isInstagram = sbn.packageName == "com.instagram.android"
    val isInstagramDm = isInstagram && isMessageNotification(sbn)
    if (isInstagramDm && title.isNotBlank()) {
      val knownChats = prefs.getStringSet("instagram_dm_candidates", emptySet())?.toMutableSet() ?: mutableSetOf()
      knownChats.add(title)
      prefs.edit().putStringSet("instagram_dm_candidates", knownChats).apply()
    }
    val isWhatsApp = sbn.packageName == "com.whatsapp" || sbn.packageName == "com.whatsapp.w4b"
    val isCall = sbn.notification.category == android.app.Notification.CATEGORY_CALL
    if (isWhatsApp && title.isNotBlank() && isMessageNotification(sbn)) {
      val knownChats = prefs.getStringSet("whatsapp_chat_candidates", emptySet())?.toMutableSet() ?: mutableSetOf()
      knownChats.add(title)
      prefs.edit().putStringSet("whatsapp_chat_candidates", knownChats).apply()
    }
    val selectedChats = prefs.getStringSet("whatsapp_selected_chats", emptySet()) ?: emptySet()
    val selectedInstagramChats = prefs.getStringSet("instagram_selected_dms", emptySet()) ?: emptySet()
    val isSelectedWhatsAppChat = isWhatsApp && title in selectedChats && isMessageNotification(sbn)
    val isSelectedInstagramDm = isInstagramDm && title in selectedInstagramChats
    val allowedToRead = isSelectedInstagramDm || isSelectedWhatsAppChat || isCall
    val maySpeakOnLockScreen = !isDeviceLocked() || isUltronActive()
    if (allowedToRead && prefs.getBoolean("read_aloud", false) && maySpeakOnLockScreen && !sensitive.containsMatchIn(title + " " + text)) {
      val key = sbn.key + ":" + sbn.postTime
      if (key != lastSpokenKey) {
        lastSpokenKey = key
        // The listener runs independently of the React screen. It asks the same
        // process-wide Gemma E2B engine used by chat, then speaks the result.
        summaryScope.launch {
          val summary = try {
            UltronGemmaRuntime.summarizeNotification(
              applicationContext,
              appLabel,
              title,
              text,
              isCall
            )
          } catch (_: Exception) {
            "Yeni bir bildirim aldın. ULTRON şu anda içeriğini özetleyemedi."
          }
          withContext(Dispatchers.Main) {
            if (ttsReady && (!isDeviceLocked() || isUltronActive())) {
              applyUltronVoice()
              tts?.speak(summary, TextToSpeech.QUEUE_ADD, null, key)
            }
          }
        }
      }
    }
  }

  private fun applyUltronVoice() {
    val prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
    val selectedIdentifier = prefs.getString("ultron_tts_voice_identifier", null)?.trim().orEmpty()
    if (selectedIdentifier.isBlank()) return
    val voices = tts?.voices ?: return
    val selectedVoice = voices.firstOrNull { voice ->
      voice.name == selectedIdentifier ||
        selectedIdentifier.endsWith(":" + voice.name) ||
        selectedIdentifier.endsWith(voice.name)
    }
    if (selectedVoice != null) {
      try {
        tts?.voice = selectedVoice
        tts?.language = Locale("tr", "TR")
      } catch (_: Exception) { }
    }
  }

  private fun isMessageNotification(sbn: StatusBarNotification): Boolean {
    val notification = sbn.notification
    val extras = notification.extras ?: Bundle.EMPTY
    return notification.category == android.app.Notification.CATEGORY_MESSAGE ||
      extras.containsKey("android.messages") ||
      extras.containsKey("android.messagingUser")
  }

  private fun isUltronActive(): Boolean =
    getSharedPreferences("ultron_runtime_state", MODE_PRIVATE)
      .getBoolean("wake_word_active", false)

  private fun isDeviceLocked(): Boolean {
    val keyguard = getSystemService(KEYGUARD_SERVICE) as KeyguardManager
    return keyguard.isDeviceLocked
  }

  private fun appLabel(pkg: String): String {
    val known = mapOf(
      "com.instagram.android" to "Instagram",
      "com.whatsapp" to "WhatsApp",
      "com.whatsapp.w4b" to "WhatsApp Business",
      "com.google.android.youtube" to "YouTube",
      "com.google.android.gm" to "Gmail",
      "com.google.android.apps.messaging" to "Mesajlar",
      "com.android.dialer" to "Telefon",
      "com.google.android.calendar" to "Takvim",
      "org.telegram.messenger" to "Telegram",
      "com.discord" to "Discord",
      "com.facebook.katana" to "Facebook",
      "com.snapchat.android" to "Snapchat",
      "com.spotify.music" to "Spotify",
      "com.x.android" to "X"
    )
    return known[pkg] ?: try {
      val info = packageManager.getApplicationInfo(pkg, 0)
      packageManager.getApplicationLabel(info).toString()
    } catch (_: Exception) { pkg.substringAfterLast('.') }
  }

  override fun onDestroy() {
    summaryScope.cancel()
    tts?.stop()
    tts?.shutdown()
    tts = null
    super.onDestroy()
  }
}
