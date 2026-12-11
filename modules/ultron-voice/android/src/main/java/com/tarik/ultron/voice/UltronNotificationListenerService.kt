package com.tarik.ultron.voice

import android.app.KeyguardManager
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.speech.tts.TextToSpeech
import android.content.Intent
import android.os.Bundle
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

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
      if (ttsReady) tts?.language = Locale("tr", "TR")
    }
  }

  override fun onNotificationPosted(sbn: StatusBarNotification) {
    if (sbn.packageName == packageName) return
    val extras = sbn.notification.extras ?: Bundle.EMPTY
    val title = extras.getCharSequence("android.title")?.toString()?.trim().orEmpty()
    val text = (extras.getCharSequence("android.bigText") ?: extras.getCharSequence("android.text"))?.toString()?.trim().orEmpty()
    if (title.isBlank() && text.isBlank()) return
    val appLabel = appLabel(sbn.packageName)
    val item = JSONObject().apply {
      put("id", sbn.key)
      put("packageName", sbn.packageName)
      put("app", appLabel)
      put("title", title)
      put("text", text)
      put("postedAt", sbn.postTime)
    }
    synchronized(this) {
      val prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
      val old = try { JSONArray(prefs.getString(HISTORY, "[]")) } catch (_: Exception) { JSONArray() }
      val next = JSONArray()
      next.put(item)
      for (i in 0 until minOf(old.length(), MAX_HISTORY - 1)) next.put(old.getJSONObject(i))
      prefs.edit().putString(HISTORY, next.toString()).apply()
    }
    val event = Intent(ACTION_NOTIFICATION).setPackage(packageName)
      .putExtra("notification", item.toString())
    sendBroadcast(event)

    val prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
    if (prefs.getBoolean("read_aloud", false) && !isDeviceLocked() && !sensitive.containsMatchIn(title + " " + text)) {
      val key = sbn.key + ":" + sbn.postTime
      if (key != lastSpokenKey) {
        lastSpokenKey = key
        val summary = summarize(appLabel, title, text)
        if (ttsReady) tts?.speak(summary, TextToSpeech.QUEUE_ADD, null, key)
      }
    }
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

  private fun summarize(app: String, title: String, text: String): String {
    val sender = title.ifBlank { app }
    val combined = (title + " " + text).lowercase(Locale("tr", "TR"))
    if (combined.contains("reel") || combined.contains("reels") || combined.contains("video gönderdi") || combined.contains("video sent")) {
      return "$sender sana $app üzerinden bir Reels veya video göndermiş."
    }
    if (text.isBlank()) return "$sender uygulamasından yeni bir $app bildirimi var."
    return "$sender, $app üzerinden bildirim gönderdi. $text"
  }

  override fun onDestroy() {
    tts?.stop()
    tts?.shutdown()
    tts = null
    super.onDestroy()
  }
}
