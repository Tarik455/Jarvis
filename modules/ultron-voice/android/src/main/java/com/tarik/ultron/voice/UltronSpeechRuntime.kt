package com.tarik.ultron.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale
import java.util.UUID
import kotlin.math.max

/**
 * Tek ortak Android Türkçe konuşma motoru.
 * Yazgı modeli kuruluysa yerel ONNX male-02 kullanılır; hata/kurulum yoksa Android TTS yedeğine geçer.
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
  @Volatile private var appContext: Context? = null
  @Volatile private var yazgiFailedForSession = false
  private var activeJob: SpeechJob? = null
  @Volatile private var activeTrack: AudioTrack? = null
  @Volatile private var speechGeneration = 0L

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
      appContext = context.applicationContext
      queue.addLast(SpeechJob(cleaned, onComplete, onError))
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
    if (activeJob != null) {
      isSpeaking = true
      return
    }
    if (queue.isEmpty()) {
      isSpeaking = false
      return
    }
    val context = appContext
    if (context != null && !yazgiFailedForSession && YazgiModelPack.isInstalled(context)) {
      val job = queue.removeFirst()
      activeJob = job
      val generation = speechGeneration
      isSpeaking = true
      Thread {
        try {
          val pcm = YazgiOnnxRuntime.get(context).synthesize(job.text)
          playPcm(pcm, generation)
          mainHandler.post {
            if (generation != speechGeneration) return@post
            activeTrack = null
            activeJob?.onComplete()
            activeJob = null
            startNext()
          }
        } catch (error: Throwable) {
          mainHandler.post {
            if (generation != speechGeneration) return@post
            activeTrack?.let { try { it.pause(); it.flush(); it.stop(); it.release() } catch (_: Exception) {} }
            activeTrack = null
            activeJob = null
            if (generation == speechGeneration) {
              yazgiFailedForSession = true
              queue.addFirst(job)
              ensureEngine(context)
            }
            startNext()
          }
        }
      }.start()
      return
    }
    if (!initialized) {
      if (context != null) ensureEngine(context)
      isSpeaking = queue.isNotEmpty()
      return
    }
    if (initializationFailed) {
      val error = IllegalStateException("Türkçe ses motoru kullanılamıyor.")
      while (queue.isNotEmpty()) queue.removeFirst().onError(error)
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

  private fun playPcm(samples: FloatArray, generation: Long) {
    require(samples.isNotEmpty()) { "Yazgı boş ses verisi üretti." }
    val minimum = AudioTrack.getMinBufferSize(
      24000, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_FLOAT
    )
    if (minimum <= 0) throw IllegalStateException("24 kHz PCM ses çıkışı bu cihazda desteklenmiyor.")
    val track = AudioTrack.Builder()
      .setAudioAttributes(AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build())
      .setAudioFormat(AudioFormat.Builder()
        .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
        .setSampleRate(24000)
        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
        .build())
      .setTransferMode(AudioTrack.MODE_STREAM)
      .setBufferSizeInBytes(max(minimum, 24000 * 2))
      .build()
    activeTrack = track
    try {
      track.play()
      var offset = 0
      while (offset < samples.size) {
        val written = track.write(samples, offset, samples.size - offset, AudioTrack.WRITE_BLOCKING)
        if (generation != speechGeneration) throw InterruptedException("Yazgı seslendirmesi durduruldu.")
        if (written < 0) throw IllegalStateException("Yazgı ses çıkışı başarısız: $written")
        if (written == 0) continue
        offset += written
      }
      // AudioTrack streaming writes only enqueue samples. Wait until the hardware
      // playback head consumes them; stopping immediately can truncate the tail.
      while (generation == speechGeneration && track.playbackHeadPosition.toLong() < samples.size.toLong()) {
        Thread.sleep(10)
      }
      if (generation != speechGeneration) throw InterruptedException("Yazgı seslendirmesi durduruldu.")
      track.stop()
    } finally {
      track.release()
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
      speechGeneration++
      YazgiOnnxRuntime.stopCurrent()
      activeTrack?.let { try { it.pause(); it.flush() } catch (_: Exception) {} }
      activeTrack = null
      engine?.stop()
      activeJob = null
      isSpeaking = false
    }
  }

  fun shutdown() {
    mainHandler.post {
      queue.clear()
      speechGeneration++
      activeJob = null
      activeTrack?.let { try { it.stop(); it.release() } catch (_: Exception) {} }
      activeTrack = null
      engine?.stop()
      engine?.shutdown()
      engine = null
      YazgiOnnxRuntime.shutdown()
      initialized = false
      initializationFailed = false
      yazgiFailedForSession = false
      isSpeaking = false
    }
  }
}
