package com.tarik.ultron.gemma

import expo.modules.kotlin.modules.Module
import expo.modules.kotlin.modules.ModuleDefinition
import android.net.Uri
import com.google.ai.edge.litertlm.Message
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest

/**
 * Native LiteRT-LM bridge for Gemma 4 E2B.
 * The model file is downloaded to app-private storage by the TypeScript service;
 * it is never packaged inside the APK.
 */
class UltronGemmaModule : Module() {
  companion object {
    private const val MODEL_SHA256 = "181938105e0eefd105961417e8da75903eacda102c4fce9ce90f50b97139a63c"
  }

  private fun verifyModelFile(context: android.content.Context, file: File): Boolean {
    val key = "${file.length()}:${file.lastModified()}"
    val prefs = context.getSharedPreferences("ultron_gemma_model", android.content.Context.MODE_PRIVATE)
    if (prefs.getString("verified_file_key", null) == key) return true

    val digest = MessageDigest.getInstance("SHA-256")
    FileInputStream(file).buffered(1024 * 1024).use { input ->
      val buffer = ByteArray(1024 * 1024)
      while (true) {
        val count = input.read(buffer)
        if (count < 0) break
        digest.update(buffer, 0, count)
      }
    }
    val actual = digest.digest().joinToString("") { byte -> "%02x".format(byte.toInt() and 0xff) }
    if (actual != MODEL_SHA256) {
      throw IllegalStateException("Gemma dosyasının SHA-256 doğrulaması başarısız. Dosya bozuk olabilir; yeniden indir.")
    }
    prefs.edit().putString("verified_file_key", key).apply()
    return true
  }

  override fun definition() = ModuleDefinition {
    Name("UltronGemma")

    AsyncFunction("isModelLoaded") {
      UltronGemmaRuntime.isLoaded()
    }

    AsyncFunction("verifyModel") { modelPath: String ->
      runBlocking(Dispatchers.IO) {
        val context = appContext.reactContext?.applicationContext
          ?: throw IllegalStateException("Android context kullanılamıyor.")
        val file = File(Uri.parse(modelPath).path ?: modelPath)
        if (!file.isFile || file.length() < 2_500_000_000L) {
          throw IllegalArgumentException("Gemma 4 E2B model dosyası eksik.")
        }
        verifyModelFile(context, file)
      }
    }

    AsyncFunction("loadModel") { modelPath: String ->
      runBlocking(Dispatchers.IO) {
        val context = appContext.reactContext?.applicationContext
          ?: throw IllegalStateException("Android context kullanılamıyor.")
        val file = File(Uri.parse(modelPath).path ?: modelPath)
        UltronGemmaRuntime.load(context, file)
      }
    }

    AsyncFunction("generate") { serializedMessages: String ->
      runBlocking(Dispatchers.IO) {
        val input = JSONArray(serializedMessages)
        if (input.length() == 0) throw IllegalArgumentException("Model mesajı boş.")

        var systemPrompt = ""
        val history = mutableListOf<Message>()
        var lastUserMessage: String? = null

        for (index in 0 until input.length()) {
          val item = input.getJSONObject(index)
          val role = item.optString("role")
          val content = item.optString("content")
          when (role) {
            "system" -> systemPrompt = content
            "user" -> {
              if (lastUserMessage != null) history.add(Message.user(lastUserMessage!!))
              lastUserMessage = content
            }
            "assistant" -> {
              if (lastUserMessage != null) {
                history.add(Message.user(lastUserMessage!!))
                lastUserMessage = null
              }
              history.add(Message.model(content))
            }
          }
        }

        val finalPrompt = lastUserMessage
          ?: throw IllegalArgumentException("Son mesaj kullanıcı mesajı olmalı.")
        val context = appContext.reactContext?.applicationContext
          ?: throw IllegalStateException("Android context kullanılamıyor.")
        UltronGemmaRuntime.generate(context, systemPrompt, history, finalPrompt)
      }
    }

    AsyncFunction("unloadModel") {
      runBlocking(Dispatchers.IO) { UltronGemmaRuntime.unload() }
    }

    OnDestroy {
      UltronGemmaRuntime.unload()
    }
  }
}
