package com.tarik.ultron.voice

import android.content.Context
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.max
import kotlin.math.sqrt

/** Shared speech path: Supertonic 3 Male M4 is primary; Android Turkish TTS is fallback. */
object UltronSpeechRuntime {
  private const val SPEECH_RATE = 0.92f
  private const val PREFS = "ultron_notification_prefs"
  private const val VOICE_PREF = "ultron_tts_voice_identifier"
  private const val PROFILE_PREF = "ultron_voice_profile"

  @Volatile var isSpeaking: Boolean = false
    private set

  private data class SpeechJob(
    val context: Context,
    val text: String,
    val onComplete: () -> Unit,
    val onError: (Throwable) -> Unit
  )

  private val mainHandler = Handler(Looper.getMainLooper())
  private val worker = Executors.newSingleThreadExecutor()
  private val queue = ArrayDeque<SpeechJob>()
  private val speechCancelled = AtomicBoolean(false)
  @Volatile private var engine: TextToSpeech? = null
  @Volatile private var initialized = false
  @Volatile private var initializationFailed = false
  private var activeJob: SpeechJob? = null
  private var activeUtteranceId: String? = null
  @Volatile private var activeAudioTrack: AudioTrack? = null

  fun speakNotification(context: Context, text: String, onComplete: () -> Unit = {}, onError: (Throwable) -> Unit = {}) =
    speak(context, text, onComplete, onError)

  fun speak(context: Context, text: String, onComplete: () -> Unit = {}, onError: (Throwable) -> Unit = {}) {
    val cleaned = text.trim()
    if (cleaned.isEmpty()) { onComplete(); return }
    mainHandler.post {
      queue.addLast(SpeechJob(context.applicationContext, cleaned, onComplete, onError))
      startNext()
    }
  }

  private fun startNext() {
    if (activeJob != null) return
    if (queue.isEmpty()) { isSpeaking = false; return }
    val job = queue.removeFirst()
    speechCancelled.set(false)
    activeJob = job
    isSpeaking = true
    val profile = job.context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
      .getString(PROFILE_PREF, "SUPERTONIC_MALE_04")
    if (profile == "SUPERTONIC_MALE_04") {
      worker.execute {
        try {
          if (!SupertonicModelPack.isInstalled(job.context)) {
            android.util.Log.i("UltronSpeech", "Supertonic modeli ilk kullanım için indiriliyor.")
            SupertonicModelPack.install(job.context)
          }
          for (chunk in splitForSpeech(job.text)) {
            if (Thread.currentThread().isInterrupted || speechCancelled.get()) throw InterruptedException("Supertonic ses üretimi durduruldu.")
            val (samples, sampleRate) = SupertonicOnnxRuntime.synthesize(job.context, chunk)
            if (speechCancelled.get()) throw InterruptedException("Supertonic ses üretimi durduruldu.")
            playAudio(samples, sampleRate)
          }
          mainHandler.post { if (activeJob === job) finishSuccessfully() }
        } catch (error: Throwable) {
          android.util.Log.e("UltronSpeech", "Supertonic üretimi başarısız; Android Türkçe TTS yedeğine geçiliyor.", error)
          mainHandler.post {
            if (activeJob === job) {
              try {
                ensureAndroidTts(job)
              } catch (fallbackError: Throwable) {
                finishWithError(IllegalStateException("Supertonic ve Android Türkçe ses motorları başlatılamadı.", fallbackError))
              }
            }
          }
        }
      }
      return
    }
    // Yazgı is intentionally no longer selected or invoked. Unknown/legacy
    // profiles use the Android Turkish TTS fallback until Supertonic is ready.
    ensureAndroidTts(job)
  }

  private fun splitForSpeech(text: String): List<String> {
    val normalized = text.replace(Regex("\\s+"), " ").trim()
    if (normalized.length <= 220) return listOf(normalized)
    val sentences = normalized.split(Regex("(?<=[.!?…])\\s+"))
    val chunks = ArrayList<String>()
    var current = StringBuilder()
    for (sentence in sentences) {
      if (current.isNotEmpty() && current.length + sentence.length + 1 > 220) {
        chunks.add(current.toString())
        current = StringBuilder()
      }
      if (sentence.length > 220) {
        sentence.chunked(200).forEach { part ->
          if (current.isNotEmpty()) { chunks.add(current.toString()); current = StringBuilder() }
          chunks.add(part)
        }
      } else {
        if (current.isNotEmpty()) current.append(' ')
        current.append(sentence)
      }
    }
    if (current.isNotEmpty()) chunks.add(current.toString())
    return chunks.filter { it.isNotBlank() }
  }

  private fun playAudio(audio: FloatArray, sampleRate: Int) {
    require(audio.isNotEmpty()) { "Supertonic boş ses verisi üretti." }
    require(sampleRate > 0) { "Supertonic geçersiz örnekleme hızı döndürdü." }
    var peak = 0f
    var sumSquares = 0.0
    for (sample in audio) {
      require(sample.isFinite()) { "Supertonic ses verisinde geçersiz sayısal değer var." }
      val magnitude = kotlin.math.abs(sample)
      if (magnitude > peak) peak = magnitude
      sumSquares += sample.toDouble() * sample.toDouble()
    }
    val rms = sqrt(sumSquares / audio.size).toFloat()
    require(peak >= 0.002f && rms >= 0.0005f) { "Supertonic ses çıktısı sessiz veya bozuk; Android TTS yedeğine geçiliyor." }

    val minBuffer = AudioTrack.getMinBufferSize(
      sampleRate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT
    )
    require(minBuffer > 0) { "Android ses çıkışı desteklenen PCM örnekleme hızını kabul etmedi." }
    val track = AudioTrack(
      AudioManager.STREAM_MUSIC, sampleRate,
      AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT,
      max(minBuffer, audio.size * 2), AudioTrack.MODE_STREAM
    )
    activeAudioTrack = track
    try {
      require(track.state == AudioTrack.STATE_INITIALIZED) { "Supertonic ses oynatıcısı başlatılamadı." }
      val pcm = ShortArray(audio.size) { index ->
        (audio[index].coerceIn(-1f, 1f) * 32767f).toInt().toShort()
      }
      track.play()
      var offset = 0
      while (offset < pcm.size) {
        if (speechCancelled.get()) throw InterruptedException("Seslendirme durduruldu.")
        val written = track.write(pcm, offset, pcm.size - offset)
        if (written < 0) throw IllegalStateException("Android ses çıkışı PCM verisini yazamadı: $written")
        if (written == 0) throw IllegalStateException("Android ses çıkışı veri kabul etmedi.")
        offset += written
      }
      val deadline = System.currentTimeMillis() + (audio.size * 1000L / sampleRate) + 6000L
      while (track.playbackHeadPosition.toLong() < pcm.size.toLong()) {
        if (speechCancelled.get()) throw InterruptedException("Seslendirme durduruldu.")
        if (System.currentTimeMillis() > deadline) throw IllegalStateException("Supertonic ses oynatımı zaman aşımına uğradı.")
        Thread.sleep(12)
      }
      track.stop()
    } finally {
      activeAudioTrack = null
      try { track.release() } catch (_: Exception) {}
    }
  }

  private fun ensureAndroidTts(job: SpeechJob) {
    if (initializationFailed) {
      finishWithError(IllegalStateException("Android Türkçe TTS başlatılamadı. Cihazın metin okuma ayarlarını kontrol et."))
      return
    }
    if (initialized) { speakActive(); return }
    if (engine != null) return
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
          val savedRate = job.context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getFloat("ultron_speech_rate", 1.0f).coerceIn(0.7f, 1.3f)
          tts.setSpeechRate(SPEECH_RATE * savedRate)
          tts.setPitch(0.88f)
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

  private fun configureTurkishMaleVoice(context: Context, tts: TextToSpeech) {
    val languageResult = tts.setLanguage(Locale("tr", "TR"))
    check(languageResult != TextToSpeech.LANG_MISSING_DATA &&
      languageResult != TextToSpeech.LANG_NOT_SUPPORTED) {
      "Cihazda Türkçe TTS desteği bulunamadı. Android metin okuma ayarlarından Türkçe ses verisini yükle."
    }
    val offline = (tts.voices ?: emptySet()).filter {
      it.locale.language.equals("tr", ignoreCase = true) && !it.isNetworkConnectionRequired
    }
    val saved = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(VOICE_PREF, null)
    val selected = offline.firstOrNull { it.name == saved }
      ?: offline.firstOrNull { voice ->
        val id = (voice.name + " " + voice.features.joinToString(" ")).lowercase(Locale.ROOT)
        listOf("male", "man", "erkek", "masculine").any(id::contains)
      } ?: offline.firstOrNull()
    if (selected != null) tts.setVoice(selected)
  }

  private fun speakActive() {
    val job = activeJob ?: return
    val id = UUID.randomUUID().toString()
    activeUtteranceId = id
    val result = engine?.speak(job.text, TextToSpeech.QUEUE_FLUSH, null, id)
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

  fun setSpeechRate(context: Context, rate: Float) {
    val safeRate = rate.coerceIn(0.7f, 1.3f)
    context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
      .edit().putFloat("ultron_speech_rate", safeRate).apply()
    mainHandler.post {
      engine?.setSpeechRate(SPEECH_RATE * safeRate)
    }
  }

  fun stop() {
    speechCancelled.set(true)
    mainHandler.post {
      engine?.stop()
      activeAudioTrack?.let { try { it.pause(); it.flush(); it.stop() } catch (_: Exception) {} }
      activeAudioTrack?.release()
      activeAudioTrack = null
      activeUtteranceId = null
      val current = activeJob
      activeJob = null
      isSpeaking = false
      current?.onError(IllegalStateException("Seslendirme kullanıcı tarafından durduruldu."))
      while (queue.isNotEmpty()) queue.removeFirst().onError(IllegalStateException("Seslendirme kullanıcı tarafından durduruldu."))
    }
  }

  fun shutdown() {
    speechCancelled.set(true)
    mainHandler.post {
      queue.clear()
      engine?.stop()
      engine?.shutdown()
      engine = null
      initialized = false
      initializationFailed = false
      activeUtteranceId = null
      activeJob = null
      activeAudioTrack?.release()
      activeAudioTrack = null
      isSpeaking = false
      SupertonicOnnxRuntime.shutdown()
    }
  }
}
