package com.tarik.ultron.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.ArrayDeque
import java.util.Locale
import java.util.UUID
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.tanh

/**
 * Process-wide local speech pipeline shared by chat, notifications and wake replies.
 *
 * The synthesis backend is deliberately isolated from PCM playback and DSP. This
 * keeps the metallic processing and output path reusable when the approved Pocket
 * TTS Turkish model is connected as a native backend later.
 */
object UltronSpeechRuntime {
  private data class Job(val text: String, val onComplete: () -> Unit)
  private data class WavData(val sampleRate: Int, val channels: Int, val pcm: ByteArray)

  private val main = Handler(Looper.getMainLooper())
  private val queue = ArrayDeque<Job>()
  @Volatile private var engine: TextToSpeech? = null
  @Volatile private var track: AudioTrack? = null
  @Volatile var isSpeaking: Boolean = false
    private set
  private var initializing = false
  private var cacheDirectory: File? = null
  private var current: Job? = null
  private var currentFile: File? = null
  private var activeId: String? = null
  private var fallbackPlayback = false

  fun speak(context: Context, text: String, onComplete: () -> Unit = {}) {
    val cleaned = text.trim()
    if (cleaned.isEmpty()) {
      onComplete()
      return
    }
    main.post {
      cacheDirectory = File(context.cacheDir, "ultron-tts").apply { mkdirs() }
      queue.addLast(Job(cleaned, onComplete))
      ensureEngine(context.applicationContext)
    }
  }

  private fun ensureEngine(context: Context) {
    if (engine != null) {
      pump()
      return
    }
    if (initializing) return
    initializing = true
    engine = TextToSpeech(context) { status ->
      initializing = false
      val active = engine
      if (status != TextToSpeech.SUCCESS || active == null) {
        try { active?.shutdown() } catch (_: Exception) {}
        engine = null
        val failed = queue.toList()
        queue.clear()
        failed.forEach { try { it.onComplete.invoke() } catch (_: Exception) {} }
      } else {
      val locale = Locale("tr", "TR")
      val voices = active.voices.orEmpty()
      val localTurkish = voices.filter { it.locale.language == "tr" && !it.isNetworkConnectionRequired }
      val selected = localTurkish.firstOrNull { it.name.contains("male", true) || it.name.contains("erkek", true) }
        ?: localTurkish.firstOrNull()
      try {
        active.language = locale
        if (selected != null) active.voice = selected
        active.setSpeechRate(0.88f)
        active.setPitch(0.78f)
      } catch (_: Exception) { }
      active.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
        override fun onStart(utteranceId: String?) {}

        override fun onDone(utteranceId: String?) {
          main.post {
            if (utteranceId != activeId) return@post
            if (fallbackPlayback) {
              finishCurrent()
            } else {
              val file = currentFile
              val job = current
              if (file == null || job == null || !file.isFile) {
                finishCurrent()
              } else {
                playGeneratedFile(file, job)
              }
            }
          }
        }

        @Deprecated("Deprecated in Java")
        override fun onError(utteranceId: String?) {
          main.post { if (utteranceId == activeId) finishCurrent() }
        }
      })
      pump()
      }
    }
  }

  private fun pump() {
    if (current != null) return
    val job = queue.pollFirst() ?: return
    val active = engine ?: run {
      queue.addFirst(job)
      return
    }
    current = job
    isSpeaking = true
    val file = File.createTempFile("ultron-voice-", ".wav", cacheDirectory)
    currentFile = file
    val synthId = "ultron-synth-" + UUID.randomUUID().toString()
    activeId = synthId
    fallbackPlayback = false
    val result = try {
      active.synthesizeToFile(job.text, Bundle(), file, synthId)
    } catch (_: Exception) {
      TextToSpeech.ERROR
    }
    if (result != TextToSpeech.SUCCESS) {
      fallbackPlayback = true
      val fallbackId = "ultron-fallback-" + UUID.randomUUID().toString()
      activeId = fallbackId
      val fallbackResult = active.speak(job.text, TextToSpeech.QUEUE_FLUSH, null, fallbackId)
      if (fallbackResult != TextToSpeech.SUCCESS) finishCurrent()
    }
  }

  private fun playGeneratedFile(file: File, job: Job) {
    val wav = try { readPcmWav(file) } catch (_: Exception) { null }
    if (wav == null) {
      val active = engine
      fallbackPlayback = true
      val fallbackId = "ultron-fallback-" + UUID.randomUUID().toString()
      activeId = fallbackId
      val fallbackResult = active?.speak(job.text, TextToSpeech.QUEUE_FLUSH, null, fallbackId)
      if (fallbackResult != TextToSpeech.SUCCESS) finishCurrent()
      return
    }
    val expectedId = activeId
    Thread({
      try {
        val processed = applyUltronTone(wav.pcm, wav.sampleRate, wav.channels)
        val channelMask = if (wav.channels == 1) AudioFormat.CHANNEL_OUT_MONO else AudioFormat.CHANNEL_OUT_STEREO
        val format = AudioFormat.Builder()
          .setSampleRate(wav.sampleRate)
          .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
          .setChannelMask(channelMask)
          .build()
        val attributes = AudioAttributes.Builder()
          .setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
          .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
          .build()
        val minimum = AudioTrack.getMinBufferSize(wav.sampleRate, channelMask, AudioFormat.ENCODING_PCM_16BIT)
        val audioTrack = AudioTrack.Builder()
          .setAudioAttributes(attributes)
          .setAudioFormat(format)
          .setBufferSizeInBytes(maxOf(minimum, 4096))
          .setTransferMode(AudioTrack.MODE_STREAM)
          .build()
        track = audioTrack
        audioTrack.play()
        var offset = 0
        while (offset < processed.size) {
          val written = audioTrack.write(processed, offset, processed.size - offset)
          if (written <= 0) break
          offset += written
        }
        try { audioTrack.stop() } catch (_: Exception) {}
        audioTrack.release()
      } catch (_: Exception) {
        // A device-specific audio output failure should not crash the assistant.
      } finally {
        main.post {
          if (current === job && activeId == expectedId) finishCurrent()
        }
      }
    }, "UltronSpeechPlayback").start()
  }

  private fun readPcmWav(file: File): WavData? {
    val bytes = file.readBytes()
    if (bytes.size < 44 || String(bytes, 0, 4, Charsets.US_ASCII) != "RIFF" ||
      String(bytes, 8, 4, Charsets.US_ASCII) != "WAVE") return null
    var offset = 12
    var sampleRate = 0
    var channels = 0
    var bits = 0
    var encoding = 0
    var pcm: ByteArray? = null
    while (offset + 8 <= bytes.size) {
      val chunkName = String(bytes, offset, 4, Charsets.US_ASCII)
      val chunkSize = ByteBuffer.wrap(bytes, offset + 4, 4).order(ByteOrder.LITTLE_ENDIAN).int
      val dataStart = offset + 8
      if (chunkSize < 0 || dataStart + chunkSize > bytes.size) return null
      when (chunkName) {
        "fmt " -> if (chunkSize >= 16) {
          val fmt = ByteBuffer.wrap(bytes, dataStart, chunkSize).order(ByteOrder.LITTLE_ENDIAN)
          encoding = fmt.short.toInt() and 0xffff
          channels = fmt.short.toInt() and 0xffff
          sampleRate = fmt.int
          fmt.int
          fmt.short
          bits = fmt.short.toInt() and 0xffff
        }
        "data" -> pcm = bytes.copyOfRange(dataStart, dataStart + chunkSize)
      }
      offset = dataStart + chunkSize + (chunkSize and 1)
    }
    if (encoding != 1 || bits != 16 || channels !in 1..2 || sampleRate !in 8000..96000 || pcm == null) return null
    return WavData(sampleRate, channels, pcm)
  }

  /**
   * Gentle low-frequency body, restrained metallic upper harmonics and soft
   * saturation. The processing is intentionally subtle to preserve consonants.
   */
  private fun applyUltronTone(input: ByteArray, sampleRate: Int, channels: Int): ByteArray {
    val output = ByteArray(input.size)
    val lowState = FloatArray(channels)
    val previousInput = FloatArray(channels)
    val previousEdge = FloatArray(channels)
    val lowAlpha = (1.0 - exp(-2.0 * PI * 165.0 / sampleRate)).toFloat()
    var index = 0
    while (index + 1 < input.size) {
      val channel = (index / 2) % channels
      val sample = (((input[index + 1].toInt() shl 8) or (input[index].toInt() and 0xff)).toShort().toInt() / 32768.0f)
      lowState[channel] += lowAlpha * (sample - lowState[channel])
      val edge = sample - lowState[channel]
      val metallic = (edge - previousInput[channel]) + 0.62f * previousEdge[channel]
      previousInput[channel] = edge
      previousEdge[channel] = metallic
      val shaped = sample * 0.91f + lowState[channel] * 0.13f + metallic * 0.055f
      val compressed = (tanh(shaped * 1.12f) / tanh(1.12f)).coerceIn(-1.0f, 1.0f)
      val pcm = (compressed * 32767.0f).toInt().coerceIn(-32768, 32767)
      output[index] = (pcm and 0xff).toByte()
      output[index + 1] = ((pcm shr 8) and 0xff).toByte()
      index += 2
    }
    return output
  }

  private fun finishCurrent() {
    try { track?.pause() } catch (_: Exception) {}
    try { track?.flush() } catch (_: Exception) {}
    try { track?.release() } catch (_: Exception) {}
    track = null
    currentFile?.delete()
    currentFile = null
    activeId = null
    fallbackPlayback = false
    val finished = current
    current = null
    isSpeaking = false
    try { finished?.onComplete?.invoke() } catch (_: Exception) {}
    pump()
  }

  fun stop() {
    main.post {
      try { engine?.stop() } catch (_: Exception) {}
      try { track?.pause() } catch (_: Exception) {}
      try { track?.flush() } catch (_: Exception) {}
      try { track?.release() } catch (_: Exception) {}
      track = null
      currentFile?.delete()
      currentFile = null
      val active = current
      current = null
      isSpeaking = false
      activeId = null
      fallbackPlayback = false
      while (queue.isNotEmpty()) {
        try { queue.removeFirst().onComplete.invoke() } catch (_: Exception) {}
      }
      try { active?.onComplete?.invoke() } catch (_: Exception) {}
    }
  }
}
