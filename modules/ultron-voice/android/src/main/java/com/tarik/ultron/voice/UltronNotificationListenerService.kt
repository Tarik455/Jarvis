package com.tarik.ultron.voice

import android.app.KeyguardManager
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import com.tarik.ultron.gemma.UltronGemmaRuntime
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import android.content.Intent
import android.os.Bundle
import android.content.ComponentName
import android.os.Build
import java.util.Locale

class UltronNotificationListenerService : NotificationListenerService() {
  companion object {
    const val ACTION_NOTIFICATION = "com.tarik.ultron.NOTIFICATION"
    const val ACTION_INCOMING_CALL = "com.tarik.ultron.INCOMING_CALL"
    @Volatile private var latestCallNotification: StatusBarNotification? = null

    fun performCallAction(action: String): Boolean {
      val notification = latestCallNotification ?: return false
      val actions = notification.notification.actions ?: return false
      val keywords = if (action == "accept") listOf("answer", "accept", "cevap", "yanıt", "yanit", "aç", "ac") else listOf("decline", "reject", "reddet", "kapat")
      val match = actions.firstOrNull { candidate ->
        val label = candidate.title?.toString()?.lowercase(Locale("tr", "TR")).orEmpty()
        keywords.any { label.contains(it) }
      } ?: return false
      return try { match.actionIntent.send(); true } catch (_: Exception) { false }
    }
    private const val PREFS = "ultron_notification_prefs"
    private val sensitive = Regex("(?i)(one[- ]?time|verification|verify|code|passcode|password|şifre|doğrulama kodu|tek kullanımlık|otp|banka|bankacılık|güvenlik kodu)")
  }

  private var lastSpokenKey = ""
  private val summaryScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

  override fun onListenerConnected() {
    super.onListenerConnected()
    // Load the already-installed Gemma engine in the background. This removes
    // cold-start model initialization from the first notification summary.
    summaryScope.launch {
      try {
        UltronGemmaRuntime.prewarm(applicationContext)
        android.util.Log.i("UltronNotifications", "Gemma bildirim motoru hazır.")
      } catch (error: Exception) {
        android.util.Log.w("UltronNotifications", "Gemma ön yükleme ertelendi; ilk kullanımda yeniden denenecek.", error)
      }
    }
    getSharedPreferences(PREFS, MODE_PRIVATE).edit()
      .putBoolean("listener_connected", true)
      .putLong("listener_last_connected_at", System.currentTimeMillis())
      .apply()
  }

  override fun onListenerDisconnected() {
    getSharedPreferences(PREFS, MODE_PRIVATE).edit()
      .putBoolean("listener_connected", false)
      .putLong("listener_last_disconnected_at", System.currentTimeMillis())
      .apply()
    super.onListenerDisconnected()
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
      try {
        requestRebind(ComponentName(this, UltronNotificationListenerService::class.java))
      } catch (_: Exception) {}
    }
  }

  override fun onNotificationPosted(sbn: StatusBarNotification) {
    if (sbn.packageName == packageName) return
    val extras = sbn.notification.extras ?: Bundle.EMPTY
    val rawTitle = extras.getCharSequence("android.title")?.toString()?.trim().orEmpty()
    val conversationTitle = extras.getCharSequence("android.conversationTitle")?.toString()?.trim().orEmpty()
    val subText = extras.getCharSequence("android.subText")?.toString()?.trim().orEmpty()
    val title = conversationTitle.ifBlank { rawTitle }
    val text = (extras.getCharSequence("android.bigText")
      ?: extras.getCharSequence("android.text"))?.toString()?.trim().orEmpty()
    if (title.isBlank() && text.isBlank()) return

    val isCallNotification = sbn.notification.category == android.app.Notification.CATEGORY_CALL
    val notificationActions = sbn.notification.actions ?: emptyArray()
    val hasAnswerAction = notificationActions.any { action ->
      val label = action.title?.toString()?.lowercase(Locale("tr", "TR")).orEmpty()
      listOf("answer", "accept", "cevap", "yanıt", "yanit", "aç", "ac").any { label.contains(it) }
    }
    val hasRejectAction = notificationActions.any { action ->
      val label = action.title?.toString()?.lowercase(Locale("tr", "TR")).orEmpty()
      listOf("decline", "reject", "reddet", "kapat").any { label.contains(it) }
    }
    val looksIncoming = Regex("(?i)(incoming|gelen arama|arama geliyor|gelen çağrı)").containsMatchIn("$title $text")
    if (isCallNotification && (hasAnswerAction || looksIncoming)) {
      latestCallNotification = sbn
      sendBroadcast(Intent(ACTION_INCOMING_CALL).setPackage(packageName)
        .putExtra("title", title).putExtra("text", text)
        .putExtra("hasAnswerAction", hasAnswerAction).putExtra("hasRejectAction", hasRejectAction))
    }

    val appLabel = appLabel(sbn.packageName)
    sendBroadcast(Intent(ACTION_NOTIFICATION).setPackage(packageName)
      .putExtra("app", appLabel)
      .putExtra("title", title)
      .putExtra("text", text)
      .putExtra("packageName", sbn.packageName))

    val prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
    val isInstagram = sbn.packageName == "com.instagram.android"
    val isWhatsApp = sbn.packageName == "com.whatsapp" || sbn.packageName == "com.whatsapp.w4b"
    val isMessage = isMessageNotification(sbn)
    val isInstagramDm = isInstagram && isMessage
    val messagingSenderNames = extras.getParcelableArray("android.messages")
      ?.mapNotNull { it as? Bundle }
      ?.mapNotNull { bundle ->
        val person = bundle.getParcelable("sender_person") as? android.app.Person
        person?.name?.toString()?.trim().orEmpty()
          .ifBlank { bundle.getCharSequence("sender")?.toString()?.trim().orEmpty() }
          .takeIf { it.isNotBlank() }
      }?.toSet().orEmpty()
    val isWhatsAppGroup = isWhatsApp && (
      extras.getBoolean("android.isGroupConversation", false) ||
        conversationTitle.isNotBlank() ||
        messagingSenderNames.size > 1 ||
        (subText.isNotBlank() && !subText.equals(appLabel, ignoreCase = true) &&
          !subText.equals(rawTitle, ignoreCase = true))
    )
    // MessagingStyle notifications can expose the sender as android.title while
    // the actual conversation is in conversationTitle/subText. Always key a
    // group by its conversation identity, never by the newest sender.
    val whatsappChatName = if (isWhatsAppGroup) {
      canonicalWhatsAppGroupName(
        conversationTitle.ifBlank {
          subText.takeIf { it.isNotBlank() && !it.equals(appLabel, true) && !it.equals(rawTitle, true) }.orEmpty()
        }.ifBlank { rawTitle.ifBlank { title } }
      )
    } else {
      // For direct chats prefer the stable messaging person/conversation label.
      val messagingUser = extras.getParcelable("android.messagingUser") as? android.app.Person
      messagingUser?.name?.toString()?.trim().orEmpty()
        .ifBlank { rawTitle.ifBlank { title } }
    }.trim()
    val chatNames = listOf(whatsappChatName, title, rawTitle, subText).filter {
      it.isNotBlank() && !it.equals(appLabel, ignoreCase = true)
    }.distinct()

    if (isInstagramDm) {
      val knownChats = prefs.getStringSet("instagram_dm_candidates", emptySet())?.toMutableSet() ?: mutableSetOf()
      knownChats.addAll(chatNames)
      prefs.edit().putStringSet("instagram_dm_candidates", knownChats).apply()
    }
    if (isWhatsApp && isMessage && whatsappChatName.isNotBlank()) {
      val knownChats = prefs.getStringSet("whatsapp_chat_candidates", emptySet())?.toMutableSet() ?: mutableSetOf()
      val canonical = canonicalWhatsAppGroupName(whatsappChatName)
      val canonicalKey = normalizeChatName(canonical)
      // Migrate legacy per-sender variants into the conversation entry. The
      // old variants are removed from both candidate and selected sets.
      val groupSenders = if (isWhatsAppGroup) messagingSenderNames else emptySet()
      val aliasKeys = groupSenders.map { normalizeChatName(it) }.toSet() +
        setOf(normalizeChatName(rawTitle), normalizeChatName(subText))
      val aliases = if (isWhatsAppGroup) {
        knownChats.filter { candidate ->
          val key = normalizeChatName(candidate)
          key != canonicalKey && (
            key in aliasKeys ||
              key.startsWith("$canonicalKey ") ||
              key.startsWith("$canonicalKey:") ||
              key.endsWith(" $canonicalKey")
          )
        }.toSet()
      } else emptySet()
      knownChats.removeAll(aliases)
      knownChats.add(canonical)
      val selected = prefs.getStringSet("whatsapp_selected_chats", emptySet())?.toMutableSet() ?: mutableSetOf()
      if (aliases.isNotEmpty()) {
        val wasAliasSelected = aliases.any { alias -> selected.any { normalizeChatName(it) == normalizeChatName(alias) } }
        selected.removeAll { item -> aliases.any { normalizeChatName(item) == normalizeChatName(it) } }
        if (wasAliasSelected) selected.add(canonical)
      }
      prefs.edit()
        .putStringSet("whatsapp_chat_candidates", knownChats)
        .putStringSet("whatsapp_selected_chats", selected)
        .apply()
    }

    val selectedChats = prefs.getStringSet("whatsapp_selected_chats", emptySet()) ?: emptySet()
    val selectedInstagramChats = prefs.getStringSet("instagram_selected_dms", emptySet()) ?: emptySet()
    val isSelectedWhatsAppChat = isWhatsApp && isMessage &&
      matchesSelectedChat(listOf(whatsappChatName), selectedChats)
    val isSelectedInstagramDm = isInstagramDm && matchesSelectedChat(chatNames, selectedInstagramChats)
    val isCall = isCallNotification
    // Incoming calls use the dedicated voice prompt instead of a generic notification summary.
    val allowedToSummarize = isSelectedInstagramDm || isSelectedWhatsAppChat
    val maySpeakNow = !isDeviceLocked() || isUltronActive()
    val summaryEnabled = prefs.getBoolean("read_aloud", true)

    if (allowedToSummarize && summaryEnabled && maySpeakNow && !sensitive.containsMatchIn("$title $text")) {
      val key = sbn.key + ":" + sbn.postTime
      if (key != lastSpokenKey) {
        lastSpokenKey = key
        summaryScope.launch {
          val summaryStartedAt = android.os.SystemClock.elapsedRealtime()
          val summary = try {
            val groupMessages = if (isWhatsAppGroup) extractWhatsAppGroupMessages(extras) else emptyList()
            val summaryText = if (groupMessages.isNotEmpty()) {
              groupMessages.joinToString("\n") { "${it.first}: ${it.second}" }
            } else text
            UltronGemmaRuntime.summarizeNotification(
              applicationContext,
              appLabel,
              if (isWhatsAppGroup) whatsappChatName else title.ifBlank { rawTitle },
              summaryText,
              isCall,
              isWhatsAppGroup
            )
          } catch (_: Exception) {
            "Yeni bir $appLabel bildirimi aldın. ULTRON şu anda özetini oluşturamıyor."
          }
          android.util.Log.i(
            "UltronNotifications",
            "Bildirim özeti ${android.os.SystemClock.elapsedRealtime() - summaryStartedAt} ms içinde hazırlandı."
          )
          withContext(Dispatchers.Main) {
            if (!isDeviceLocked() || isUltronActive()) {
              UltronSpeechRuntime.speakNotification(applicationContext, summary, onError = { error ->
                android.util.Log.e("UltronNotifications", "Bildirim seslendirilemedi", error)
              })
            }
          }
        }
      }
    }
  }

  private fun canonicalWhatsAppGroupName(value: String): String =
    value.trim()
      .replace(Regex("(?i)\\s*\\(\\d+\\s+mesaj\\).*?$"), "")
      .replace(Regex("\\s*[:：]\\s*[~〜].*$"), "")
      .trim()

  private fun extractWhatsAppGroupMessages(extras: Bundle): List<Pair<String, String>> {
    val bundles = extras.getParcelableArray("android.messages")
      ?.mapNotNull { it as? Bundle }
      .orEmpty()
    return bundles.mapNotNull { bundle ->
      val message = bundle.getCharSequence("text")?.toString()?.trim().orEmpty()
      if (message.isBlank()) return@mapNotNull null
      val person = bundle.getParcelable("sender_person") as? android.app.Person
      val sender = person?.name?.toString()?.trim()
        .orEmpty()
        .ifBlank { bundle.getCharSequence("sender")?.toString()?.trim().orEmpty() }
        .ifBlank { "Bir grup üyesi" }
      sender to message
    }.takeLast(8)
  }

  private fun matchesSelectedChat(candidates: List<String>, selected: Set<String>): Boolean {
    val selectedNormalized = selected.map { normalizeChatName(it) }.filter { it.isNotBlank() }.toSet()
    return candidates.any { normalizeChatName(it) in selectedNormalized }
  }

  private fun normalizeChatName(value: String): String =
    value.trim().lowercase(Locale("tr", "TR")).replace(Regex("\\s+"), " ")

  private fun isMessageNotification(sbn: StatusBarNotification): Boolean {
    val notification = sbn.notification
    val extras = notification.extras ?: Bundle.EMPTY
    val template = extras.getString("android.template").orEmpty()
    return notification.category == android.app.Notification.CATEGORY_MESSAGE ||
      extras.containsKey("android.messages") ||
      extras.containsKey("android.messagingUser") ||
      template.contains("MessagingStyle")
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

  override fun onNotificationRemoved(sbn: StatusBarNotification) {
    if (latestCallNotification?.key == sbn.key) latestCallNotification = null
    super.onNotificationRemoved(sbn)
  }

  override fun onDestroy() {
    latestCallNotification = null
    getSharedPreferences(PREFS, MODE_PRIVATE).edit()
      .putBoolean("listener_connected", false)
      .apply()
    summaryScope.cancel()
    super.onDestroy()
  }
}
