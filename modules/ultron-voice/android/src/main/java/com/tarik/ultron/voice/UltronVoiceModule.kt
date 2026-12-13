package com.tarik.ultron.voice

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.ComponentName
import android.app.NotificationManager
import android.provider.Settings
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.os.Bundle
import android.os.Build
import android.content.pm.PackageManager
import android.net.Uri
import androidx.core.content.ContextCompat
import expo.modules.kotlin.Promise
import expo.modules.kotlin.modules.Module
import expo.modules.kotlin.modules.ModuleDefinition
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.ZipInputStream
import kotlinx.coroutines.launch

class UltronVoiceModule : Module() {
  private var receiver: BroadcastReceiver? = null
  private var dictationRecognizer: SpeechRecognizer? = null

  companion object {
    private const val MODEL_DIR = "vosk-model-small-tr-0.3"
    private const val MODEL_URL = "https://alphacephei.com/vosk/models/vosk-model-small-tr-0.3.zip"

    // The Turkish 0.3 model is an older, flat Kaldi layout. It does NOT
    // contain conf/model.conf or the newer am/conf/graph directory tree.
    private val REQUIRED_MODEL_FILES = listOf(
      "final.mdl",
      "Gr.fst",
      "HCLr.fst",
      "mfcc.conf",
      "word_boundary.int",
      "ivector/final.ie",
      "ivector/final.dubm",
      "ivector/final.mat"
    )

    private fun isValidModel(directory: File): Boolean =
      REQUIRED_MODEL_FILES.all { File(directory, it).isFile && File(directory, it).length() > 0L }
  }

  override fun definition() = ModuleDefinition {
    Name("UltronVoice")
    Events("onWakeWord", "onRecognizedText", "onVoiceStatus", "onNotificationPosted", "onIncomingCall", "onDictationResult", "onDictationStatus")

    OnCreate {
      val context = appContext.reactContext?.applicationContext ?: return@OnCreate
      val eventReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
          when (intent?.action) {
            UltronWakeWordService.ACTION_WAKE -> sendEvent("onWakeWord", mapOf("phrase" to "Ultron"))
            UltronWakeWordService.ACTION_COMMAND -> sendEvent("onRecognizedText", mapOf("text" to (intent.getStringExtra("text") ?: "")))
            UltronWakeWordService.ACTION_STATUS -> sendEvent("onVoiceStatus", mapOf("status" to (intent.getStringExtra("status") ?: "")))
            UltronNotificationListenerService.ACTION_NOTIFICATION -> {
              sendEvent("onNotificationPosted", mapOf(
                "app" to (intent.getStringExtra("app") ?: ""),
                "title" to (intent.getStringExtra("title") ?: ""),
                "text" to (intent.getStringExtra("text") ?: ""),
                "packageName" to (intent.getStringExtra("packageName") ?: "")
              ))
            }
            UltronNotificationListenerService.ACTION_INCOMING_CALL -> {
              sendEvent("onIncomingCall", mapOf(
                "title" to (intent.getStringExtra("title") ?: ""),
                "text" to (intent.getStringExtra("text") ?: ""),
                "hasAnswerAction" to intent.getBooleanExtra("hasAnswerAction", false),
                "hasRejectAction" to intent.getBooleanExtra("hasRejectAction", false)
              ))
            }
          }
        }
      }
      val filter = IntentFilter().apply {
        addAction(UltronWakeWordService.ACTION_WAKE)
        addAction(UltronWakeWordService.ACTION_COMMAND)
        addAction(UltronWakeWordService.ACTION_STATUS)
        addAction(UltronNotificationListenerService.ACTION_NOTIFICATION)
        addAction(UltronNotificationListenerService.ACTION_INCOMING_CALL)
      }
      receiver = eventReceiver
      ContextCompat.registerReceiver(context, eventReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    OnDestroy {
      val context = appContext.reactContext?.applicationContext
      if (context != null) {
        receiver?.let { try { context.unregisterReceiver(it) } catch (_: Exception) {} }
      }
      receiver = null
      dictationRecognizer?.destroy()
      dictationRecognizer = null
    }

    AsyncFunction("speak") { text: String, promise: Promise ->
      val context = appContext.reactContext?.applicationContext
      if (context == null) {
        promise.reject("E_CONTEXT", "Android context kullanılamıyor.", null)
      } else {
        UltronSpeechRuntime.speak(
          context,
          text,
          onComplete = { promise.resolve(true) },
          onError = { error ->
            promise.reject("E_ULTRON_TTS", error.message ?: "ULTRON Türkçe ses üretilemedi.", error)
          }
        )
      }
    }

    AsyncFunction("stopSpeaking") {
      UltronSpeechRuntime.stop()
      true
    }

    AsyncFunction("startDictation") {
      val context = appContext.reactContext?.applicationContext ?: throw IllegalStateException("Android context kullanılamıyor.")
      if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) throw SecurityException("Mikrofon izni gerekli.")
      if (!SpeechRecognizer.isRecognitionAvailable(context)) throw IllegalStateException("Cihazda konuşma tanıma servisi bulunamadı.")
      appContext.mainQueue.launch {
        try {
          dictationRecognizer?.destroy()
          // Prefer Android's on-device recognizer when the installed speech service supports it.
          // Fall back to the system recognizer only when no on-device Turkish engine is available.
          val recognizer = if (
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            SpeechRecognizer.isOnDeviceRecognitionAvailable(context)
          ) {
            SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
          } else {
            SpeechRecognizer.createSpeechRecognizer(context)
          }
          dictationRecognizer = recognizer
          recognizer.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) { sendEvent("onDictationStatus", mapOf("status" to "listening")) }
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onError(error: Int) {
              sendEvent("onDictationStatus", mapOf("status" to "error", "code" to error))
              dictationRecognizer?.destroy()
              dictationRecognizer = null
            }
            override fun onResults(results: Bundle?) {
              val recognized = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
              if (recognized.isNotBlank()) sendEvent("onDictationResult", mapOf("text" to recognized))
              sendEvent("onDictationStatus", mapOf("status" to "stopped"))
              dictationRecognizer?.destroy(); dictationRecognizer = null
            }
            override fun onPartialResults(partialResults: Bundle?) {}
            override fun onEvent(eventType: Int, params: Bundle?) {}
          })
          val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "tr-TR")
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "tr-TR")
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
            putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1100L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 850L)
          }
          recognizer.startListening(intent)
        } catch (error: Exception) { sendEvent("onDictationStatus", mapOf("status" to "error")); throw error }
      }
      true
    }

    AsyncFunction("stopDictation") {
      appContext.mainQueue.launch {
        dictationRecognizer?.let { recognizer -> try { recognizer.stopListening() } catch (_: Exception) {} }
      }
      true
    }

    AsyncFunction("isModelInstalled") {
      val context = appContext.reactContext?.applicationContext ?: return@AsyncFunction false
      isValidModel(File(context.filesDir, MODEL_DIR))
    }

    AsyncFunction("installModel") { promise: Promise ->
      val context = appContext.reactContext?.applicationContext
      if (context == null) {
        promise.reject("E_CONTEXT", "Android context kullanılamıyor.", null)
        return@AsyncFunction
      }
      Thread {
        var archive: File? = null
        var temp: File? = null
        try {
          val target = File(context.filesDir, MODEL_DIR)
          if (isValidModel(target)) {
            promise.resolve("Türkçe Vosk modeli hazır.")
            return@Thread
          }

          archive = File(context.cacheDir, "vosk-tr-model.zip")
          val connection = (URL(MODEL_URL).openConnection() as HttpURLConnection).apply {
            connectTimeout = 20000
            readTimeout = 120000
            instanceFollowRedirects = true
            requestMethod = "GET"
          }
          try {
            val response = connection.responseCode
            if (response != HttpURLConnection.HTTP_OK) {
              throw IllegalStateException("Model sunucusu HTTP $response yanıtı verdi.")
            }
            connection.inputStream.use { input ->
              FileOutputStream(archive).use { output -> input.copyTo(output) }
            }
          } finally {
            connection.disconnect()
          }
          if (archive.length() < 1024 * 1024) {
            throw IllegalStateException("İndirilen dosya model arşivi kadar büyük değil; indirme kesilmiş olabilir.")
          }

          temp = File(context.filesDir, "vosk-tr-extract")
          if (temp.exists()) temp.deleteRecursively()
          temp.mkdirs()

          ZipInputStream(archive.inputStream().buffered()).use { zip ->
            var entry = zip.nextEntry
            while (entry != null) {
              val parts = entry.name.split('/').filter { it.isNotBlank() }
              // Official archive paths may begin with either
              // vosk-model-small-tr-0.3/ or models/vosk-model-small-tr-0.3/.
              val modelFolderIndex = parts.indexOf(MODEL_DIR)
              val relativeParts = if (modelFolderIndex >= 0) {
                parts.drop(modelFolderIndex + 1)
              } else {
                // Also accept an archive whose entries are already model-root relative.
                parts
              }
              if (relativeParts.isNotEmpty()) {
                val relative = relativeParts.joinToString(File.separator)
                val out = File(temp, relative)
                if (!out.canonicalPath.startsWith(temp.canonicalPath + File.separator)) {
                  throw IllegalStateException("Geçersiz model arşivi yolu.")
                }
                if (entry.isDirectory) {
                  out.mkdirs()
                } else {
                  out.parentFile?.mkdirs()
                  FileOutputStream(out).use { zip.copyTo(it) }
                }
              }
              zip.closeEntry()
              entry = zip.nextEntry
            }
          }

          if (!isValidModel(temp)) {
            val missing = REQUIRED_MODEL_FILES.filterNot { File(temp, it).isFile && File(temp, it).length() > 0L }
            throw IllegalStateException("Türkçe Vosk arşivi eksik veya farklı biçimde. Bulunamayan dosyalar: ${missing.joinToString(", ")}")
          }
          if (target.exists()) target.deleteRecursively()
          if (!temp.renameTo(target)) throw IllegalStateException("Model dosyaları yerleştirilemedi.")
          promise.resolve("Türkçe Vosk modeli indirildi ve doğrulandı.")
        } catch (error: Exception) {
          temp?.deleteRecursively()
          promise.reject("E_VOSK_MODEL", error.message ?: "Vosk modeli indirilemedi.", error)
        } finally {
          archive?.delete()
        }
      }.start()
    }

    AsyncFunction("performCallNotificationAction") { action: String ->
      require(action == "accept" || action == "reject") { "Geçersiz arama işlemi." }
      UltronCallAccessibilityService.performCallAction(action) || UltronNotificationListenerService.performCallAction(action)
    }

    AsyncFunction("openCallAccessibilitySettings") {
      val context = appContext.reactContext?.applicationContext ?: throw IllegalStateException("Android context kullanılamıyor.")
      context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
      true
    }

    AsyncFunction("placeCall") { phone: String ->
      val context = appContext.reactContext?.applicationContext ?: throw IllegalStateException("Android context kullanılamıyor.")
      if (ContextCompat.checkSelfPermission(context, Manifest.permission.CALL_PHONE) != PackageManager.PERMISSION_GRANTED) throw SecurityException("Arama izni verilmedi.")
      val number = phone.filter { it.isDigit() || it == '+' }
      if (number.isBlank()) throw IllegalArgumentException("Telefon numarası geçersiz.")
      val intent = Intent(Intent.ACTION_CALL, Uri.parse("tel:$number")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
      context.startActivity(intent)
      true
    }

    AsyncFunction("hasNotificationAccess") {
      val context = appContext.reactContext?.applicationContext ?: return@AsyncFunction false
      val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
      manager.isNotificationListenerAccessGranted(ComponentName(context, UltronNotificationListenerService::class.java))
    }

    AsyncFunction("isNotificationListenerConnected") {
      val context = appContext.reactContext?.applicationContext ?: return@AsyncFunction false
      context.getSharedPreferences("ultron_notification_prefs", Context.MODE_PRIVATE)
        .getBoolean("listener_connected", false)
    }

    AsyncFunction("isIgnoringBatteryOptimizations") {
      val context = appContext.reactContext?.applicationContext ?: return@AsyncFunction false
      if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) true
      else {
        val power = context.getSystemService(Context.POWER_SERVICE) as android.os.PowerManager
        power.isIgnoringBatteryOptimizations(context.packageName)
      }
    }

    AsyncFunction("openAppBatterySettings") {
      val context = appContext.reactContext?.applicationContext ?: throw IllegalStateException("Android context kullanılamıyor.")
      val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
        .setData(android.net.Uri.parse("package:" + context.packageName))
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
      context.startActivity(intent)
      true
    }

    AsyncFunction("openNotificationAccessSettings") {
      val context = appContext.reactContext?.applicationContext ?: throw IllegalStateException("Android context kullanılamıyor.")
      context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
      true
    }

    AsyncFunction("setNotificationReadAloud") { enabled: Boolean ->
      val context = appContext.reactContext?.applicationContext ?: throw IllegalStateException("Android context kullanılamıyor.")
      context.getSharedPreferences("ultron_notification_prefs", Context.MODE_PRIVATE).edit().putBoolean("read_aloud", enabled).apply()
      true
    }

    AsyncFunction("getNotificationReadAloud") {
      val context = appContext.reactContext?.applicationContext ?: return@AsyncFunction false
      context.getSharedPreferences("ultron_notification_prefs", Context.MODE_PRIVATE).getBoolean("read_aloud", true)
    }

    AsyncFunction("getInstagramDmCandidates") {
      val context = appContext.reactContext?.applicationContext
      if (context == null) {
        listOf<String>()
      } else {
        val preferences = context.getSharedPreferences("ultron_notification_prefs", Context.MODE_PRIVATE)
        val stored: Set<String>? = preferences.getStringSet("instagram_dm_candidates", null)
        stored?.toList()?.sorted() ?: listOf<String>()
      }
    }

    AsyncFunction("getSelectedInstagramDms") {
      val context = appContext.reactContext?.applicationContext
      if (context == null) {
        listOf<String>()
      } else {
        val preferences = context.getSharedPreferences("ultron_notification_prefs", Context.MODE_PRIVATE)
        val stored: Set<String>? = preferences.getStringSet("instagram_selected_dms", null)
        stored?.toList()?.sorted() ?: listOf<String>()
      }
    }

    AsyncFunction("setSelectedInstagramDms") { chats: List<String> ->
      val context = appContext.reactContext?.applicationContext ?: throw IllegalStateException("Android context kullanılamıyor.")
      context.getSharedPreferences("ultron_notification_prefs", Context.MODE_PRIVATE)
        .edit().putStringSet("instagram_selected_dms", chats.filter { it.isNotBlank() }.toSet()).apply()
      true
    }

    AsyncFunction("isSupertonicModelPackInstalled") {
      val context = appContext.reactContext?.applicationContext ?: return@AsyncFunction false
      SupertonicModelPack.isInstalled(context)
    }

    AsyncFunction("installSupertonicModelPack") { promise: Promise ->
      val context = appContext.reactContext?.applicationContext
      if (context == null) {
        promise.reject("E_CONTEXT", "Android context kullanılamıyor.", null)
        return@AsyncFunction
      }
      Thread {
        try {
          promise.resolve(SupertonicModelPack.install(context))
        } catch (error: Exception) {
          promise.reject("E_SUPERTONIC_MODEL", error.message ?: "Supertonic model paketi kurulamadı.", error)
        }
      }.start()
    }

    AsyncFunction("isYazgiModelPackInstalled") {
      val context = appContext.reactContext?.applicationContext ?: return@AsyncFunction false
      YazgiModelPack.isInstalled(context)
    }

    AsyncFunction("installYazgiModelPack") { promise: Promise ->
      val context = appContext.reactContext?.applicationContext
      if (context == null) {
        promise.reject("E_CONTEXT", "Android context kullanılamıyor.", null)
        return@AsyncFunction
      }
      Thread {
        try {
          promise.resolve(YazgiModelPack.install(context))
        } catch (error: Exception) {
          promise.reject("E_YAZGI_MODEL", error.message ?: "Yazgı model paketi kurulamadı.", error)
        }
      }.start()
    }

    AsyncFunction("setSpeechRate") { rate: Double ->
      val context = appContext.reactContext?.applicationContext ?: throw IllegalStateException("Android context kullanılamıyor.")
      val safeRate = rate.toFloat().coerceIn(0.7f, 1.3f)
      UltronSpeechRuntime.setSpeechRate(context, safeRate)
      safeRate.toDouble()
    }

    AsyncFunction("getSpeechRate") {
      val context = appContext.reactContext?.applicationContext ?: return@AsyncFunction 1.0
      context.getSharedPreferences("ultron_notification_prefs", Context.MODE_PRIVATE)
        .getFloat("ultron_speech_rate", 1.0f).coerceIn(0.7f, 1.3f).toDouble()
    }

    AsyncFunction("setVoiceProfile") { profile: String ->
      require(profile == "ANDROID_MALE" || profile == "SUPERTONIC_MALE_02") { "Desteklenmeyen ses profili." }
      val context = appContext.reactContext?.applicationContext ?: throw IllegalStateException("Android context kullanılamıyor.")
      context.getSharedPreferences("ultron_notification_prefs", Context.MODE_PRIVATE)
        .edit().putString("ultron_voice_profile", profile).apply()
      true
    }

    AsyncFunction("getVoiceProfile") {
      val context = appContext.reactContext?.applicationContext ?: return@AsyncFunction "SUPERTONIC_MALE_02"
      val saved = context.getSharedPreferences("ultron_notification_prefs", Context.MODE_PRIVATE)
        .getString("ultron_voice_profile", "SUPERTONIC_MALE_02")
      if (saved == "ANDROID_MALE") "ANDROID_MALE" else "SUPERTONIC_MALE_02"
    }

    AsyncFunction("setNotificationVoiceIdentifier") { identifier: String ->
      val context = appContext.reactContext?.applicationContext ?: throw IllegalStateException("Android context kullanılamıyor.")
      context.getSharedPreferences("ultron_notification_prefs", Context.MODE_PRIVATE)
        .edit().putString("ultron_tts_voice_identifier", identifier).apply()
      true
    }

    AsyncFunction("getWhatsAppChatCandidates") {
      val context = appContext.reactContext?.applicationContext
      if (context == null) {
        listOf<String>()
      } else {
        val preferences = context.getSharedPreferences("ultron_notification_prefs", Context.MODE_PRIVATE)
        val stored: Set<String>? = preferences.getStringSet("whatsapp_chat_candidates", null)
        stored?.toList()?.sorted() ?: listOf<String>()
      }
    }

    AsyncFunction("getSelectedWhatsAppChats") {
      val context = appContext.reactContext?.applicationContext
      if (context == null) {
        listOf<String>()
      } else {
        val preferences = context.getSharedPreferences("ultron_notification_prefs", Context.MODE_PRIVATE)
        val stored: Set<String>? = preferences.getStringSet("whatsapp_selected_chats", null)
        stored?.toList()?.sorted() ?: listOf<String>()
      }
    }

    AsyncFunction("setSelectedWhatsAppChats") { chats: List<String> ->
      val context = appContext.reactContext?.applicationContext ?: throw IllegalStateException("Android context kullanılamıyor.")
      context.getSharedPreferences("ultron_notification_prefs", Context.MODE_PRIVATE)
        .edit().putStringSet("whatsapp_selected_chats", chats.filter { it.isNotBlank() }.toSet()).apply()
      true
    }

    AsyncFunction("getInstalledApps") {
      val context = appContext.reactContext?.applicationContext ?: return@AsyncFunction emptyList<Map<String, String>>()
      val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
      context.packageManager.queryIntentActivities(intent, PackageManager.MATCH_ALL)
        .mapNotNull { resolve ->
          val activity = resolve.activityInfo ?: return@mapNotNull null
          if (activity.packageName == context.packageName) return@mapNotNull null
          mapOf(
            "packageName" to activity.packageName,
            "label" to resolve.loadLabel(context.packageManager).toString()
          )
        }
        .distinctBy { it["packageName"] }
        .sortedBy { it["label"]?.lowercase() }
    }

    AsyncFunction("launchApp") { packageName: String ->
      val context = appContext.reactContext?.applicationContext ?: throw IllegalStateException("Android context kullanılamıyor.")
      val launch = context.packageManager.getLaunchIntentForPackage(packageName)
        ?: throw IllegalArgumentException("Bu uygulama açılamıyor veya cihazda yüklü değil.")
      launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
      context.startActivity(launch)
      true
    }

    AsyncFunction("startWakeWord") {
      val context = appContext.reactContext?.applicationContext ?: throw IllegalStateException("Android context kullanılamıyor.")
      if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
        throw SecurityException("Mikrofon izni gerekli.")
      }
      val model = File(context.filesDir, MODEL_DIR)
      if (!isValidModel(model)) throw IllegalStateException("Önce Türkçe Vosk modelini indir.")
      val intent = Intent(context, UltronWakeWordService::class.java)
      ContextCompat.startForegroundService(context, intent)
      true
    }

    AsyncFunction("stopWakeWord") {
      val context = appContext.reactContext?.applicationContext ?: return@AsyncFunction false
      context.stopService(Intent(context, UltronWakeWordService::class.java))
      true
    }

    AsyncFunction("setWakeWordPaused") { paused: Boolean ->
      val context = appContext.reactContext?.applicationContext ?: throw IllegalStateException("Android context kullanılamıyor.")
      val action = if (paused) UltronWakeWordService.ACTION_PAUSE else UltronWakeWordService.ACTION_RESUME
      context.startService(Intent(context, UltronWakeWordService::class.java).setAction(action))
      true
    }

    AsyncFunction("consumeWakeChatRequest") {
      val activity = appContext.currentActivity ?: return@AsyncFunction false
      val shouldOpenChat = activity.intent?.getBooleanExtra("ultron_open_chat", false) == true
      if (shouldOpenChat) activity.intent.removeExtra("ultron_open_chat")
      shouldOpenChat
    }

    AsyncFunction("consumeWakeCommand") {
      val context = appContext.reactContext?.applicationContext ?: return@AsyncFunction ""
      val prefs = context.getSharedPreferences("ultron_runtime_state", Context.MODE_PRIVATE)
      val command = prefs.getString("pending_wake_command", "").orEmpty()
      prefs.edit().remove("pending_wake_command").apply()
      command
    }
  }
}
