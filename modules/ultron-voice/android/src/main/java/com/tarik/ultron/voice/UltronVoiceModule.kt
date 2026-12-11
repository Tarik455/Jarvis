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
              val parts = entry.name.replace('\\\\', '/').split('/').filter { it.isNotBlank() }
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
  }
}
