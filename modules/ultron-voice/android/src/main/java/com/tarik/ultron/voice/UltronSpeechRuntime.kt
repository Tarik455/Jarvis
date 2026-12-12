package com.tarik.ultron.voice

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale
import java.util.UUID

/**
 * Ortak Android TTS yolu. Yazgı ONNX altyapısı bilerek korunur ancak bu
 * çalışma zamanında çağrılmaz, kurulmaz veya APK derlemesine eklenmez.
 */
object UltronSpeechRuntime {
  private const val SPEECH_RATE = 0.92f
  private const val PREFS = "ultron_notification_prefs"
  private const val VOICE_PREF = "ultron_tts_voice_identifier"

  @Volatile var isSpeaking: Boolean = false
    private set

  private data class SpeechJob(
    val context: Context,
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
  private var activeUtteranceId: String? = null

  /** Notification summaries use the exact same initialized TTS engine and queue as chat speech. */
  fun speakNotification(
    context: Context,
    text: String,
    onComplete: () -> Unit = {},
    onError: (Throwable) -> Unit = {}
  ) = speak(context, text, onComplete, onError)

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
      queue.addLast(SpeechJob(context.applicationContext, cleaned, onComplete, onError))
      startNext()
    }
  }

  private fun startNext() {
    if (activeJob != null) return
    if (queue.isEmpty()) {
      isSpeaking = false
      return
    }
    val job = queue.removeFirst()
    activeJob = job
    isSpeaking = true
    if (initializationFailed) {
      finishWithError(IllegalStateException("Android Türkçe erkek TTS başlatılamadı. Cihazın metin okuma ayarlarını kontrol et."))
      return
    }
    if (!initialized) {
      if (engine == null) {
        engine = TextToSpeech(job.context) { status ->
          mainHandler.post {
            val tts = engine
            if (status != TextToSpeech.SUCCESS || tts == null) {
              initializationFailed = true
              finishWithError(IllegalStateException("Android metin okuma motoru başlatılamadı."))
              return@post
            }
            try {
              configureTurkishMaleVoice(job.context, tts)
              tts.setSpeechRate(SPEECH_RATE)
              tts.setPitch(1.0f)
              tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {}
                override fun onDone(utteranceId: String?) {
                  mainHandler.post {
                    if (utteranceId != null && utteranceId == activeUtteranceId) {
                      activeUtteranceId = null
                      finishSuccessfully()
                    }
                  }
                }
                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) {
                  mainHandler.post {
                    if (utteranceId != null && utteranceId == activeUtteranceId) {
                      activeUtteranceId = null
                      finishWithError(IllegalStateException("Android Türkçe seslendirme başarısız oldu."))
                    }
                  }
                }
                override fun onError(utteranceId: String?, errorCode: Int) {
                  mainHandler.post {
                    if (utteranceId != null && utteranceId == activeUtteranceId) {
                      activeUtteranceId = null
                      finishWithError(IllegalStateException("Android seslendirme hatası: $errorCode"))
                    }
                  }
                }
              })
              initialized = true
              speakActive()
            } catch (error: Throwable) {
              initializationFailed = true
              finishWithError(error)
            }
          }
        }
      }
      return
    }
    speakActive()
  }

  private fun configureTurkishMaleVoice(context: Context, tts: TextToSpeech) {
    // Start with Turkish language support. Do not require voice names to expose
    // gender metadata: many Android TTS engines omit that information entirely.
    val languageResult = tts.setLanguage(Locale("tr", "TR"))
    check(languageResult != TextToSpeech.LANG_MISSING_DATA &&
      languageResult != TextToSpeech.LANG_NOT_SUPPORTED) {
      "Cihazda Türkçe TTS desteği bulunamadı. Android metin okuma ayarlarından Türkçe ses verisini yükle."
    }

    val installedOfflineTurkish = (tts.voices ?: emptySet()).filter { voice ->
      voice.locale.language.equals("tr", ignoreCase = true) &&
        !voice.isNetworkConnectionRequired
    }
    val savedIdentifier = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
      .getString(VOICE_PREF, null)

    // Prefer a previously selected voice, then a voice explicitly marked male.
    // If Android does not expose gender metadata, use its first offline Turkish
    // voice rather than disabling all speech for the entire app.
    val selected = installedOfflineTurkish.firstOrNull { it.name == savedIdentifier }
      ?: installedOfflineTurkish.firstOrNull { voice ->
        val identity = (voice.name + " " + voice.features.joinToString(" ")).lowercase(Locale.ROOT)
        listOf("male", "man", "erkek", "masculine").any { token -> identity.contains(token) }
      }
      ?: installedOfflineTurkish.firstOrNull()

    if (selected != null) {
      // setLanguage above is a safe fallback if a device-specific voice cannot be selected.
      tts.setVoice(selected)
    }
  }

  private fun speakActive() {
    val job = activeJob ?: return
    val utteranceId = UUID.randomUUID().toString()
    activeUtteranceId = utteranceId
    val result = engine?.speak(job.text, TextToSpeech.QUEUE_FLUSH, null, utteranceId)
    if (result != TextToSpeech.SUCCESS) {
      activeUtteranceId = null
      finishWithError(IllegalStateException("Android Türkçe seslendirmeyi başlatamadı."))
    }
  }

  private fun finishSuccessfully() {
    val job = activeJob ?: return
    activeJob = null
    isSpeaking = false
    job.onComplete()
    startNext()
  }

  private fun finishWithError(error: Throwable) {
    val job = activeJob ?: return
    activeJob = null
    activeUtteranceId = null
    isSpeaking = false
    job.onError(error)
    startNext()
  }

  fun stop() {
    mainHandler.post {
      val cancellation = IllegalStateException("Seslendirme kullanıcı tarafından durduruldu.")
      engine?.stop()
      activeUtteranceId = null
      val current = activeJob
      activeJob = null
      isSpeaking = false
      current?.onError(cancellation)
      while (queue.isNotEmpty()) {
        queue.removeFirst().onError(cancellation)
      }
    }
  }

  fun shutdown() {
    mainHandler.post {
      queue.clear()
      engine?.stop()
      engine?.shutdown()
      engine = null
      initialized = false
      initializationFailed = false
      activeUtteranceId = null
      activeJob = null
      isSpeaking = false
    }
  }
}
