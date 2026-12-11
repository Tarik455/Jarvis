package com.tarik.ultron.gemma

import expo.modules.kotlin.modules.Module
import expo.modules.kotlin.modules.ModuleDefinition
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

/**
 * Native LiteRT-LM bridge for Gemma 4 E4B.
 * The model file is downloaded to app-private storage by the TypeScript service;
 * it is never packaged inside the APK.
 */
class UltronGemmaModule : Module() {
  private var engine: Engine? = null
  private var loadedPath: String? = null

  private fun closeEngine() {
    try { engine?.close() } catch (_: Exception) {}
    engine = null
    loadedPath = null
  }

  override fun definition() = ModuleDefinition {
    Name("UltronGemma")

    AsyncFunction("isModelLoaded") {
      engine != null && loadedPath != null
    }

    AsyncFunction("loadModel") { modelPath: String ->
      withContext(Dispatchers.IO) {
        val context = appContext.reactContext?.applicationContext
          ?: throw IllegalStateException("Android context kullanılamıyor.")
        val file = File(modelPath)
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
          if (memoryInfo.availMem < 4_000_000_000L) {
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
