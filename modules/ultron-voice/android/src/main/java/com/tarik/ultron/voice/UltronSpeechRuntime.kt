package com.tarik.ultron.voice

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale
import java.util.UUID

/**
 * Tek ortak Android Türkçe TTS motoru.
 * Sohbet, bildirimler ve uyandırma yanıtları aynı motoru ve ses profilini kullanır.
 */
object UltronSpeechRuntime {
  @Volatile var isSpeaking: Boolean = false
    private set

  private data class SpeechJob(
    val text: String,
    val onComplete: () -> Unit,
    val onError: (Throwable) -> Unit
  )

  private val mainHandler = Handler(Looper.getMainLooper())
  private val queue = ArrayDeque<SpeechJob>()
  @Volatile private var engine: TextToSpeech? = null
  @Volatile private var initialized = false
  @Volatile private var initializationFailed = false
  private var activeJob: SpeechJob? = null

  fun speak(
    context: Context,
    text: String,
    onComplete: () -> Unit = {},
    onError: (Throwable) -> Unit = {}
  ) {
    val cleaned = text.trim()
    if (cleaned.isEmpty()) {
      onComplete()
      return
    }
    mainHandler.post {
      queue.addLast(SpeechJob(cleaned, onComplete, onError))
      ensureEngine(context.applicationContext)
      startNext()
    }
  }

  private fun ensureEngine(context: Context) {
    if (engine != null || initializationFailed) return
    engine = TextToSpeech(context) { status ->
      mainHandler.post {
        val tts = engine
        if (status != TextToSpeech.SUCCESS || tts == null) {
          initializationFailed = true
          val error = IllegalStateException("Android Türkçe ses motoru başlatılamadı.")
          while (queue.isNotEmpty()) queue.removeFirst().onError(error)
          isSpeaking = false
          return@post
        }
        val languageResult = tts.setLanguage(Locale("tr", "TR"))
        if (languageResult == TextToSpeech.LANG_MISSING_DATA ||
          languageResult == TextToSpeech.LANG_NOT_SUPPORTED
        ) {
          initializationFailed = true
          val error = IllegalStateException("Cihazda Türkçe ses verisi bulunamadı. Android metin okuma ayarlarından Türkçe ses yüklenmeli.")
          while (queue.isNotEmpty()) queue.removeFirst().onError(error)
          isSpeaking = false
          return@post
        }
        tts.setSpeechRate(0.86f)
        tts.setPitch(0.78f)
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
          override fun onStart(utteranceId: String?) {}
          override fun onDone(utteranceId: String?) {
            mainHandler.post {
              activeJob?.onComplete()
              activeJob = null
              startNext()
            }
          }
          @Deprecated("Deprecated in Java")
          override fun onError(utteranceId: String?) {
            mainHandler.post { failActive(IllegalStateException("Android Türkçe seslendirme başarısız oldu.")) }
          }
          override fun onError(utteranceId: String?, errorCode: Int) {
            mainHandler.post { failActive(IllegalStateException("Android Türkçe seslendirme hatası: $errorCode")) }
          }
        })
        initialized = true
        startNext()
      }
    }
  }

  private fun startNext() {
    if (!initialized || activeJob != null) {
      isSpeaking = activeJob != null || queue.isNotEmpty()
      return
    }
    if (queue.isEmpty()) {
      isSpeaking = false
      return
    }
    val job = queue.removeFirst()
    activeJob = job
    isSpeaking = true
    val result = engine?.speak(job.text, TextToSpeech.QUEUE_FLUSH, null, UUID.randomUUID().toString())
    if (result != TextToSpeech.SUCCESS) {
      failActive(IllegalStateException("Android ses motoru konuşmayı başlatamadı."))
    }
  }

  private fun failActive(error: Throwable) {
    activeJob?.onError(error)
    activeJob = null
    startNext()
  }

  fun stop() {
    mainHandler.post {
      queue.clear()
      engine?.stop()
      activeJob = null
      isSpeaking = false
    }
  }

  fun shutdown() {
    mainHandler.post {
      queue.clear()
      activeJob = null
      engine?.stop()
      engine?.shutdown()
      engine = null
      initialized = false
      initializationFailed = false
      isSpeaking = false
    }
  }
}
