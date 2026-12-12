package com.tarik.ultron.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale
import java.util.UUID
import java.util.concurrent.CancellationException
import java.util.concurrent.Executors

/**
 * Tek ortak konuşma yolu: önce cihaz içindeki Yazgı male-02, hata/model yoksa
 * Android Türkçe TTS yedeği. Sohbet ve bildirimler aynı API'yi kullanır.
 */
object UltronSpeechRuntime {
  private const val SAMPLE_RATE = 24_000
  private const val SPEECH_RATE = 0.92f
  private const val YAZGI_PLAYBACK_RATE = (SAMPLE_RATE * SPEECH_RATE).toInt()

  @Volatile var isSpeaking: Boolean = false
    private set

  private data class SpeechJob(
    val text: String,
    val onComplete: () -> Unit,
    val onError: (Throwable) -> Unit
  )

  private val mainHandler = Handler(Looper.getMainLooper())
  private val queue = ArrayDeque<SpeechJob>()
  private val inferenceExecutor = Executors.newSingleThreadExecutor { runnable ->
    Thread(runnable, "Ultron-Yazgi-TTS").apply { isDaemon = true }
  }

  @Volatile private var engine: TextToSpeech? = null
  @Volatile private var initialized = false
  @Volatile private var initializationFailed = false
  @Volatile private var appContext: Context? = null
  @Volatile private var activeTrack: AudioTrack? = null
  @Volatile private var modelInstallAttempted = false
  @Volatile private var activeUtteranceId: String? = null
  @Volatile private var speechGeneration = 0L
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
      appContext = context.applicationContext
      queue.addLast(SpeechJob(cleaned, onComplete, onError))
      startNext()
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

    val context = appContext ?: run {
      val job = queue.removeFirst()
      job.onError(IllegalStateException("Android uygulama bağlamı kullanılamıyor."))
      startNext()
      return
    }
    val job = queue.removeFirst()
    activeJob = job
    isSpeaking = true
    val generation = speechGeneration

    inferenceExecutor.execute {
      try {
        // Model paketi APK assets içindeyse ilk konuşmada uygulamanın özel alanına kurulur.
        if (!modelInstallAttempted) {
          try {
            if (!YazgiModelPack.isInstalled(context)) YazgiModelPack.install(context)
          } finally {
            // Avoid re-hashing the full model pack before every utterance.
            modelInstallAttempted = true
          }
        }
        if (generation != speechGeneration) throw CancellationException("Konuşma iptal edildi.")
        val audio = YazgiOnnxRuntime.get(context).synthesize(job.text)
        if (generation != speechGeneration) throw CancellationException("Konuşma iptal edildi.")
        validateAudio(audio)
        playYazgiAudio(audio, generation)
        mainHandler.post {
          if (generation == speechGeneration && activeJob === job) finishActiveSuccessfully()
        }
      } catch (error: Throwable) {
        if (generation != speechGeneration || error is CancellationException) return@execute
        // Yazgı paketi bulunamazsa veya ONNX üretimi başarısız olursa konuşma kaybolmasın.
        mainHandler.post {
          if (generation == speechGeneration && activeJob === job) startAndroidFallback(job)
        }
      }
    }
  }

  private fun validateAudio(audio: FloatArray) {
    require(audio.isNotEmpty()) { "Yazgı boş ses üretti." }
    var peak = 0f
    for (sample in audio) {
      require(sample.isFinite()) { "Yazgı geçersiz ses örneği üretti." }
      peak = maxOf(peak, kotlin.math.abs(sample))
    }
    require(peak > 1e-6f) { "Yazgı sessiz ses üretti." }
  }

  private fun playYazgiAudio(audio: FloatArray, generation: Long) {
    val minBuffer = AudioTrack.getMinBufferSize(
      SAMPLE_RATE,
      AudioFormat.CHANNEL_OUT_MONO,
      AudioFormat.ENCODING_PCM_16BIT
    )
    check(minBuffer > 0) { "Android ses çıkışı başlatılamadı: buffer=$minBuffer" }

    val track = AudioTrack(
      AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build(),
      AudioFormat.Builder()
        .setSampleRate(SAMPLE_RATE)
        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
        .build(),
      maxOf(minBuffer, 8_192),
      AudioTrack.MODE_STREAM,
      AudioManager.AUDIO_SESSION_ID_GENERATE
    )
    check(track.state == AudioTrack.STATE_INITIALIZED) {
      track.release()
      "Yazgı ses kanalı oluşturulamadı."
    }

    activeTrack = track
    try {
      // 24 kHz kaynağı 0.92 hızda çalar; aynı zamanda istenen daha tok tonu korur.
      val playbackRateResult = track.setPlaybackRate(YAZGI_PLAYBACK_RATE)
      check(playbackRateResult == AudioTrack.SUCCESS) { "Yazgı 0.92 ses hızı ayarlanamadı." }
      track.play()
      val chunkSize = 4_096
      var offset = 0
      while (offset < audio.size && generation == speechGeneration) {
        val count = minOf(chunkSize, audio.size - offset)
        val pcm = ShortArray(count) { index ->
          (audio[offset + index].coerceIn(-1f, 1f) * Short.MAX_VALUE).toInt().toShort()
        }
        val written = track.write(pcm, 0, pcm.size, AudioTrack.WRITE_BLOCKING)
        check(written > 0) { "Yazgı ses verisi hoparlöre aktarılamadı: $written" }
        offset += written
      }
      val playbackDeadline = System.nanoTime() +
        ((audio.size.toDouble() / YAZGI_PLAYBACK_RATE.toDouble()) * 1_000_000_000.0).toLong() +
        10_000_000_000L
      while (generation == speechGeneration &&
        track.playbackHeadPosition.toLong() < audio.size.toLong()
      ) {
        check(System.nanoTime() < playbackDeadline) { "Yazgı ses oynatımı zaman aşımına uğradı." }
        check(track.playState == AudioTrack.PLAYSTATE_PLAYING) { "Yazgı ses oynatımı beklenmedik şekilde durdu." }
        Thread.sleep(20)
      }
      if (generation != speechGeneration) throw CancellationException("Konuşma iptal edildi.")
    } finally {
      if (activeTrack === track) activeTrack = null
      try {
        if (track.playState == AudioTrack.PLAYSTATE_PLAYING) track.stop()
      } catch (_: Exception) {}
      track.release()
    }
  }

  private fun startAndroidFallback(job: SpeechJob) {
    val context = appContext
    if (context == null) {
      finishActiveWithError(IllegalStateException("Android uygulama bağlamı kullanılamıyor."))
      return
    }
    if (!initialized) {
      ensureAndroidEngine(context)
      return
    }
    if (initializationFailed) {
      finishActiveWithError(IllegalStateException("Yazgı kullanılamadı ve Android Türkçe ses motoru da başlatılamadı."))
      return
    }
    val utteranceId = UUID.randomUUID().toString()
    activeUtteranceId = utteranceId
    val result = engine?.speak(
      job.text,
      TextToSpeech.QUEUE_FLUSH,
      null,
      utteranceId
    )
    if (result != TextToSpeech.SUCCESS) {
      finishActiveWithError(IllegalStateException("Yazgı kullanılamadı; Android ses yedeği konuşmayı başlatamadı."))
    }
  }

  private fun ensureAndroidEngine(context: Context) {
    if (engine != null || initializationFailed) return
    engine = TextToSpeech(context) { status ->
      mainHandler.post {
        val tts = engine
        if (status != TextToSpeech.SUCCESS || tts == null) {
          initializationFailed = true
          finishActiveWithError(IllegalStateException("Android Türkçe ses motoru başlatılamadı."))
          return@post
        }
        val languageResult = tts.setLanguage(Locale("tr", "TR"))
        if (languageResult == TextToSpeech.LANG_MISSING_DATA ||
          languageResult == TextToSpeech.LANG_NOT_SUPPORTED
        ) {
          initializationFailed = true
          finishActiveWithError(IllegalStateException("Cihazda Türkçe ses verisi bulunamadı. Android metin okuma ayarlarından Türkçe ses yüklenmeli."))
          return@post
        }
        tts.setSpeechRate(SPEECH_RATE)
        tts.setPitch(1.0f)
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
          override fun onStart(utteranceId: String?) {}
          override fun onDone(utteranceId: String?) {
            mainHandler.post {
              if (utteranceId != null && utteranceId == activeUtteranceId) {
                activeUtteranceId = null
                finishActiveSuccessfully()
              }
            }
          }
          @Deprecated("Deprecated in Java")
          override fun onError(utteranceId: String?) {
            mainHandler.post {
              if (utteranceId != null && utteranceId == activeUtteranceId) {
                activeUtteranceId = null
                finishActiveWithError(IllegalStateException("Android Türkçe seslendirme başarısız oldu."))
              }
            }
          }
          override fun onError(utteranceId: String?, errorCode: Int) {
            mainHandler.post {
              if (utteranceId != null && utteranceId == activeUtteranceId) {
                activeUtteranceId = null
                finishActiveWithError(IllegalStateException("Android Türkçe seslendirme hatası: $errorCode"))
              }
            }
          }
        })
        initialized = true
        activeJob?.let { startAndroidFallback(it) }
      }
    }
  }

  private fun finishActiveSuccessfully() {
    val job = activeJob ?: return
    activeUtteranceId = null
    activeJob = null
    isSpeaking = false
    job.onComplete()
    startNext()
  }

  private fun finishActiveWithError(error: Throwable) {
    val job = activeJob ?: return
    activeUtteranceId = null
    activeJob = null
    isSpeaking = false
    job.onError(error)
    startNext()
  }

  fun stop() {
    mainHandler.post {
      queue.clear()
      speechGeneration++
      YazgiOnnxRuntime.stopCurrent()
      try { activeTrack?.pause(); activeTrack?.flush(); activeTrack?.stop() } catch (_: Exception) {}
      activeTrack = null
      engine?.stop()
      activeUtteranceId = null
      activeJob = null
      isSpeaking = false
    }
  }

  fun shutdown() {
    mainHandler.post {
      queue.clear()
      speechGeneration++
      YazgiOnnxRuntime.stopCurrent()
      try { activeTrack?.stop() } catch (_: Exception) {}
      activeTrack = null
      activeJob = null
      activeUtteranceId = null
      engine?.stop()
      engine?.shutdown()
      engine = null
      initialized = false
      initializationFailed = false
      modelInstallAttempted = false
      isSpeaking = false
      YazgiOnnxRuntime.shutdown()
    }
  }
}
