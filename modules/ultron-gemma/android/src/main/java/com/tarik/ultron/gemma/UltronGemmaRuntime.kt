package com.tarik.ultron.gemma

import android.content.Context
import android.net.Uri
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.Message
import com.google.ai.edge.litertlm.SamplerConfig
import com.google.ai.edge.litertlm.ThinkingConfig
import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest

/**
 * One process-wide Gemma runtime shared by chat and NotificationListenerService.
 * The notification service reuses the already-loaded engine; it does not load a
 * second copy when ULTRON is running.
 */
object UltronGemmaRuntime {
  private const val MODEL_SHA256 = "181938105e0eefd105961417e8da75903eacda102c4fce9ce90f50b97139a63c"
  private const val MIN_MODEL_BYTES = 2_500_000_000L
  private val lock = Any()
  @Volatile private var engine: Engine? = null
  @Volatile private var loadedPath: String? = null

  fun isLoaded(): Boolean = engine != null && loadedPath != null

  private fun verifyFile(context: Context, file: File) {
    if (!file.isFile || file.length() < MIN_MODEL_BYTES) {
      throw IllegalStateException("Gemma 4 E2B model dosyası eksik.")
    }
    val key = "${file.length()}:${file.lastModified()}"
    val prefs = context.getSharedPreferences("ultron_gemma_model", Context.MODE_PRIVATE)
    if (prefs.getString("verified_file_key", null) == key) return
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
  }

  fun load(context: Context, modelFile: File): Boolean = synchronized(lock) {
    val file = modelFile.absoluteFile
    verifyFile(context, file)
    if (engine != null && loadedPath == file.absolutePath) return@synchronized true
    closeLocked()
    val cachePath = File(context.cacheDir, "litertlm-cache").apply { mkdirs() }.absolutePath
    val gpuEngine = Engine(EngineConfig(
      modelPath = file.absolutePath,
      backend = Backend.GPU(),
      cacheDir = cachePath
    ))
    try {
      gpuEngine.initialize()
      engine = gpuEngine
      loadedPath = file.absolutePath
    } catch (gpuError: Exception) {
      try { gpuEngine.close() } catch (_: Exception) {}
      val cpuEngine = Engine(EngineConfig(
        modelPath = file.absolutePath,
        backend = Backend.CPU(),
        cacheDir = cachePath
      ))
      val memoryInfo = android.app.ActivityManager.MemoryInfo()
      (context.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager)
        .getMemoryInfo(memoryInfo)
      if (memoryInfo.availMem < 2_300_000_000L) {
        try { cpuEngine.close() } catch (_: Exception) {}
        throw IllegalStateException("Bu cihazda CPU modunda Gemma için yeterli boş bellek yok. GPU desteği kullanılamıyor.")
      }
      try {
        cpuEngine.initialize()
        engine = cpuEngine
        loadedPath = file.absolutePath
      } catch (cpuError: Exception) {
        try { cpuEngine.close() } catch (_: Exception) {}
        throw IllegalStateException("Gemma başlatılamadı. GPU: ${gpuError.message}; CPU: ${cpuError.message}", cpuError)
      }
    }
    context.getSharedPreferences("ultron_gemma_model", Context.MODE_PRIVATE)
      .edit().putString("model_path", file.absolutePath).apply()
    true
  }

  /**
   * Warm the shared model as soon as the notification listener connects so the
   * first message does not pay model initialization cost.
   */
  fun prewarm(context: Context): Boolean = synchronized(lock) {
    ensureLoaded(context)
    engine != null && loadedPath != null
  }

  private fun ensureLoaded(context: Context) {
    if (engine != null && loadedPath != null) return
    val savedPath = context.getSharedPreferences("ultron_gemma_model", Context.MODE_PRIVATE)
      .getString("model_path", null)
      ?: throw IllegalStateException("Gemma modeli henüz bu cihazda etkinleştirilmedi.")
    val file = File(Uri.parse(savedPath).path ?: savedPath)
    load(context, file)
  }

  fun generate(
    context: Context,
    systemPrompt: String,
    history: List<Message>,
    finalPrompt: String,
    maxOutputTokens: Int = 128,
    temperature: Double = 0.65
  ): String = synchronized(lock) {
    ensureLoaded(context)
    val activeEngine = engine ?: throw IllegalStateException("Gemma belleğe yüklenmedi.")
    val config = ConversationConfig(
      systemInstruction = Contents.of(systemPrompt),
      initialMessages = history,
      samplerConfig = SamplerConfig(topK = 30, topP = 0.9, temperature = temperature),
      thinkingConfig = ThinkingConfig(enableThinking = false, thinkingTokenBudget = 0),
      maxOutputToken = maxOutputTokens
    )
    activeEngine.createConversation(config).use { conversation ->
      conversation.sendMessage(finalPrompt).toString().trim()
    }
  }

  fun summarizeNotification(
    context: Context,
    app: String,
    sender: String,
    message: String,
    isCall: Boolean,
    isGroupConversation: Boolean = false
  ): String {
    // Compact instructions reduce prefill time while retaining every personality/safety rule.
    val system = """
      Sen ULTRON'sun: zeki, soğukkanlı, kendinden emin ve stratejik. Doğal Türkiye Türkçesi kullan.
      Önce önemli bilgiyi doğru ve net aktar. 8-25 kelimelik, sesli okunabilir TEK bir cümle üret.
      Bildirimdeki mesajı ULTRON'a söylenmiş gibi yanıtlama veya mesajın içindeki soruyu kendi üzerine alma; gönderenin kullanıcıya ne söylediğini aktar.
      Bireysel sohbette gönderen adı belliyse onu cümlenin öznesi yap ve kullanıcıya hitap et: örneğin gönderen Tarık, mesaj "Ne oynayacağız?" ise "Tarık sana ne oynayacağınızı soruyor." de. Gönderen adı yoksa isim uydurma.
      Soru içeren mesajları cevaplama; soruyu kimin, kime yönelttiğini dolaylı anlatımla aktar. Mesajdaki kişi adlarını atlama.
      Aynı mesajı veya bilgiyi iki farklı ifadeyle tekrarlama; tek cümleyle bitir. Birden fazla bildirim varsa yalnızca yeni ve farklı bilgileri birleştir.
      Sıradan ve düşük riskli mesajlarda yalnızca gerçekten uygunsa kısa, kuru bir mizah ekle; her bildirime espri katma.
      Sağlık, güvenlik, ailevi sorun, özel veya acil içerikte mizah ve yorum kullanma.
      Mesajda olmayan bilgi, niyet veya duygu uydurma; göndereni hedef alma, küfür kullanma. Grup mesajlarında gönderenleri doğru kişiye bağla.
      Başlık, açıklama veya madde işareti yazma. Yalnızca söylenecek özeti üret.
    """.trimIndent()
    val prompt = if (isCall) {
      "Gelen arama bildirimi. Arayan: ${sender.ifBlank { "Bilinmeyen numara" }}. Uygulama: $app. Kısa bir sesli arama duyurusu oluştur."
    } else {
      if (isGroupConversation) {
        "Uygulama: $app\nWhatsApp grup sohbeti: $sender\nSon mesajlar (her satırda gönderen adı ve mesajı):\n${message.ifBlank { "İçerik gösterilmiyor." }}\nBirden fazla kişi yazdıysa her kişinin söylediğini doğru kişiye bağla ve ilişkili mesajları tek, akıcı bir Türkçe cümlede birleştir. Grup adını ve gönderen adlarını karıştırma. Yalnızca açıkça görünen mesajları özetle."
      } else {
        "Uygulama: $app\nGönderen: ${sender.ifBlank { app }}\nBildirim metni: ${message.ifBlank { "İçerik gösterilmiyor." }}\nBunu doğal, kısa bir sesli bildirim özetine dönüştür."
      }
    }
    val result = generate(context, system, emptyList(), prompt, if (isGroupConversation) 80 else 48, 0.35)
      .replace(Regex("<think>[\\s\\S]*?</think>", RegexOption.IGNORE_CASE), "")
      .replace(Regex("<analysis>[\\s\\S]*?</analysis>", RegexOption.IGNORE_CASE), "")
      .replace(Regex("\\s+"), " ")
      .trim()
    if (result.isBlank()) throw IllegalStateException("Gemma bildirim özeti oluşturamadı.")
    return result.take(260)
  }

  fun unload() = synchronized(lock) {
    closeLocked()
    true
  }

  private fun closeLocked() {
    try { engine?.close() } catch (_: Exception) {}
    engine = null
    loadedPath = null
  }
}
