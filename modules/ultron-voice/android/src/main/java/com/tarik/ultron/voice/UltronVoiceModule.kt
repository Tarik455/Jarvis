package com.tarik.ultron.voice

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import expo.modules.kotlin.Promise
import expo.modules.kotlin.modules.Module
import expo.modules.kotlin.modules.ModuleDefinition
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.ZipInputStream

class UltronVoiceModule : Module() {
  private var receiver: BroadcastReceiver? = null

  override fun definition() = ModuleDefinition {
    Name("UltronVoice")
    Events("onWakeWord", "onRecognizedText", "onVoiceStatus")

    OnCreate {
      val context = appContext.reactContext?.applicationContext ?: return@OnCreate
      val eventReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
          when (intent?.action) {
            UltronWakeWordService.ACTION_WAKE -> sendEvent("onWakeWord", mapOf("phrase" to "Ultron"))
            UltronWakeWordService.ACTION_COMMAND -> sendEvent("onRecognizedText", mapOf("text" to (intent.getStringExtra("text") ?: "")))
            UltronWakeWordService.ACTION_STATUS -> sendEvent("onVoiceStatus", mapOf("status" to (intent.getStringExtra("status") ?: "")))
          }
        }
      }
      val filter = IntentFilter().apply {
        addAction(UltronWakeWordService.ACTION_WAKE)
        addAction(UltronWakeWordService.ACTION_COMMAND)
        addAction(UltronWakeWordService.ACTION_STATUS)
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
    }

    AsyncFunction("isModelInstalled") {
      val context = appContext.reactContext?.applicationContext ?: return@AsyncFunction false
      File(context.filesDir, "vosk-model-small-tr-0.3/conf/model.conf").exists()
    }

    AsyncFunction("installModel") { promise: Promise ->
      val context = appContext.reactContext?.applicationContext
      if (context == null) {
        promise.reject("E_CONTEXT", "Android context kullanılamıyor.", null)
        return@AsyncFunction
      }
      Thread {
        try {
          val target = File(context.filesDir, "vosk-model-small-tr-0.3")
          if (File(target, "conf/model.conf").exists()) {
            promise.resolve("Türkçe Vosk modeli hazır.")
            return@Thread
          }
          val archive = File(context.cacheDir, "vosk-tr-model.zip")
          val connection = (URL("https://alphacephei.com/vosk/models/vosk-model-small-tr-0.3.zip").openConnection() as HttpURLConnection).apply {
            connectTimeout = 20000
            readTimeout = 60000
            instanceFollowRedirects = true
          }
          connection.inputStream.use { input -> FileOutputStream(archive).use { output -> input.copyTo(output) } }
          connection.disconnect()
          val temp = File(context.filesDir, "vosk-tr-extract")
          if (temp.exists()) temp.deleteRecursively()
          temp.mkdirs()
          ZipInputStream(archive.inputStream().buffered()).use { zip ->
            var entry = zip.nextEntry
            while (entry != null) {
              val relative = entry.name.substringAfter('/', "")
              if (relative.isNotEmpty()) {
                val out = File(temp, relative)
                if (!out.canonicalPath.startsWith(temp.canonicalPath + File.separator)) throw IllegalStateException("Geçersiz model arşivi.")
                if (entry.isDirectory) out.mkdirs() else {
                  out.parentFile?.mkdirs()
                  FileOutputStream(out).use { zip.copyTo(it) }
                }
              }
              zip.closeEntry()
              entry = zip.nextEntry
            }
          }
          if (!File(temp, "conf/model.conf").exists()) throw IllegalStateException("Model arşivi beklenen dosyaları içermiyor.")
          if (target.exists()) target.deleteRecursively()
          if (!temp.renameTo(target)) throw IllegalStateException("Model dosyaları yerleştirilemedi.")
          archive.delete()
          promise.resolve("Türkçe Vosk modeli indirildi ve kuruldu.")
        } catch (error: Exception) {
          promise.reject("E_VOSK_MODEL", error.message ?: "Vosk modeli indirilemedi.", error)
        }
      }.start()
    }

    AsyncFunction("startWakeWord") {
      val context = appContext.reactContext?.applicationContext ?: throw IllegalStateException("Android context kullanılamıyor.")
      if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
        throw SecurityException("Mikrofon izni gerekli.")
      }
      val model = File(context.filesDir, "vosk-model-small-tr-0.3/conf/model.conf")
      if (!model.exists()) throw IllegalStateException("Önce Türkçe Vosk modelini indir.")
      val intent = Intent(context, UltronWakeWordService::class.java)
      ContextCompat.startForegroundService(context, intent)
      true
    }

    AsyncFunction("stopWakeWord") {
      val context = appContext.reactContext?.applicationContext ?: return@AsyncFunction false
      context.stopService(Intent(context, UltronWakeWordService::class.java))
      true
    }
  }
}
