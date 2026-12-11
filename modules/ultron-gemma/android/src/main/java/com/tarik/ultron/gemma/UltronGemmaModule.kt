package com.tarik.ultron.gemma

import expo.modules.kotlin.modules.Module
import expo.modules.kotlin.modules.ModuleDefinition
import android.net.Uri
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.Message
import com.google.ai.edge.litertlm.SamplerConfig
import com.google.ai.edge.litertlm.ThinkingConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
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

  private var engine: Engine? = null
  private var loadedPath: String? = null

  private fun closeEngine() {
    try { engine?.close() } catch (_: Exception) {}
    engine = null
    loadedPath = null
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
      engine != null && loadedPath != null
    }

    AsyncFunction("verifyModel") { modelPath: String ->
      withContext(Dispatchers.IO) {
        val context = appContext.reactContext?.applicationContext
          ?: throw IllegalStateException("Android context kullanılamıyor.")
        val file = File(Uri.parse(modelPath).path ?: modelPath)
        if (!file.isFile || file.length() < 2_500_000_000L) {
          throw IllegalArgumentException("Gemma 4 E4B model dosyası eksik.")
        }
        verifyModelFile(context, file)
      }
    }

    AsyncFunction("loadModel") { modelPath: String ->
      withContext(Dispatchers.IO) {
        val context = appContext.reactContext?.applicationContext
          ?: throw IllegalStateException("Android context kullanılamıyor.")
        val file = File(Uri.parse(modelPath).path ?: modelPath)
        if (!file.isFile || file.length() < 3_400_000_000L) {
          throw IllegalArgumentException("Gemma 4 E4B model dosyası eksik veya bozuk.")
        }
        if (engine != null && loadedPath == file.absolutePath) return@withContext true

        closeEngine()
        val cachePath = File(context.cacheDir, "litertlm-cache").apply { mkdirs() }.absolutePath

        // Prefer GPU acceleration. If the device driver does not support it,
        // retry with CPU so the app can still run on supported devices.
        val gpuEngine = Engine(EngineConfig(
          modelPath = file.absolutePath,
          backend = Backend.GPU(),
          cacheDir = cachePath
        ))
        try {
          gpuEngine.initialize()
          engine = gpuEngine
          loadedPath = file.absolutePath
          true
        } catch (gpuError: Exception) {
          try { gpuEngine.close() } catch (_: Exception) {}
          val cpuEngine = Engine(EngineConfig(
            modelPath = file.absolutePath,
            backend = Backend.CPU(),
            cacheDir = cachePath
          ))
          val memoryInfo = android.app.ActivityManager.MemoryInfo()
          (context.getSystemService(android.content.Context.ACTIVITY_SERVICE) as android.app.ActivityManager)
            .getMemoryInfo(memoryInfo)
          if (memoryInfo.availMem < 2_300_000_000L) {
            try { cpuEngine.close() } catch (_: Exception) {}
            throw IllegalStateException("Bu cihazda CPU modunda Gemma için yeterli boş bellek yok. GPU desteği kullanılamıyor.")
          }
          try {
            cpuEngine.initialize()
            engine = cpuEngine
            loadedPath = file.absolutePath
            true
          } catch (cpuError: Exception) {
            try { cpuEngine.close() } catch (_: Exception) {}
            throw IllegalStateException(
              "Gemma başlatılamadı. GPU: ${gpuError.message}; CPU: ${cpuError.message}",
              cpuError
            )
          }
        }
      }
    }

    AsyncFunction("generate") { serializedMessages: String ->
      withContext(Dispatchers.IO) {
        val activeEngine = engine ?: throw IllegalStateException("Gemma belleğe yüklenmedi.")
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

        val config = ConversationConfig(
          systemInstruction = Contents.of(systemPrompt),
          initialMessages = history,
          samplerConfig = SamplerConfig(topK = 30, topP = 0.9, temperature = 0.7),
          thinkingConfig = ThinkingConfig(enableThinking = false, thinkingTokenBudget = 0),
          maxOutputToken = 256
        )
        activeEngine.createConversation(config).use { conversation ->
          conversation.sendMessage(finalPrompt).text.trim()
        }
      }
    }

    AsyncFunction("unloadModel") {
      withContext(Dispatchers.IO) {
        closeEngine()
        true
      }
    }

    OnDestroy {
      closeEngine()
    }
  }
}
