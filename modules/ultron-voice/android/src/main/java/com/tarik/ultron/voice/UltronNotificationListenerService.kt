package com.tarik.ultron.voice

import android.app.KeyguardManager
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.speech.tts.TextToSpeech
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
    if (allowedToRead && prefs.getBoolean("read_aloud", false) && !isDeviceLocked() && !sensitive.containsMatchIn(title + " " + text)) {
      val key = sbn.key + ":" + sbn.postTime
      if (key != lastSpokenKey) {
        lastSpokenKey = key
        val summary = if (isCall) callSummary(title) else summarize(appLabel, title, text)
        if (ttsReady) {
          applyUltronVoice()
          tts?.speak(summary, TextToSpeech.QUEUE_ADD, null, key)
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

  private fun callSummary(rawName: String): String {
    val name = rawName.trim().ifBlank { "Bilinmeyen bir numara" }
    val lower = name.lowercase(Locale("tr", "TR"))
    val caller = when (lower) {
      "annem", "anne", "mom", "mother" -> "Annen"
      "babam", "baba", "dad", "father" -> "Baban"
      "ablam" -> "Ablan"
      "ağabeyim", "abim" -> "Ağabeyin"
      "kardeşim" -> "Kardeşin"
      "eşim" -> "Eşin"
      "dedem" -> "Deden"
      "ninem", "anneannem", "babaannem" -> "Ninen"
      else -> "$name"
    }
    return "$caller seni arıyor. Açmamı ister misin?"
  }

  private fun summarize(app: String, title: String, text: String): String {
    val sender = title.ifBlank { app }
    val message = text.trim()
    if (message.isBlank()) return "$sender, $app üzerinden sana bir bildirim göndermiş."
    if (sensitive.containsMatchIn(message)) return "$sender sana $app üzerinden hassas bir bildirim göndermiş. İçeriğini güvenliğin için seslendirmiyorum."

    val lower = message.lowercase(Locale("tr", "TR"))
    val clean = message.replace(Regex("\\s+"), " ").trim().trimEnd('.', '!', '?')
    val question = clean.endsWith("?") || lower.startsWith("ne ") || lower.startsWith("nasıl ") ||
      lower.startsWith("nerede") || lower.startsWith("kaç ") || lower.startsWith("hangi ")
    val invitation = Regex("(?i)\\b(girelim|buluşalım|gel|gelsene|oynayalım|oyun girelim|çıkalım|yapalım)\\b").containsMatchIn(lower)
    val request = Regex("(?i)\\b(arar mısın|yazar mısın|gönderir misin|bakar mısın|yardım eder misin|atabilir misin)\\b").containsMatchIn(lower)
    val greeting = Regex("(?i)^(selam|merhaba|günaydın|iyi akşamlar|iyi geceler)\\b").containsMatchIn(lower)
    val reel = lower.contains("reel") || lower.contains("video gönderdi") || lower.contains("video sent")

    if (reel) return "$sender sana $app üzerinden bir video veya Reels göndermiş."
    if (question) {
      val normalized = clean.replaceFirstChar { if (it.isLowerCase()) it.titlecase(Locale("tr", "TR")) else it.toString() }
      return "$sender sana şunu soruyor: $normalized?"
    }
    if (invitation) return "$sender seninle bir şeyler yapmak istiyor: $clean."
    if (request) return "$sender senden bir ricada bulunuyor: $clean."
    if (greeting) return "$sender sana selam gönderiyor."
    if (lower.startsWith("❤️") || lower.contains("seni seviyorum")) return "$sender sana sevgi dolu bir mesaj göndermiş."
    return "$sender sana $app üzerinden bir mesaj göndermiş. Mesajın konusu: $clean."
  }

  override fun onDestroy() {
    tts?.stop()
    tts?.shutdown()
    tts = null
    super.onDestroy()
  }
}
