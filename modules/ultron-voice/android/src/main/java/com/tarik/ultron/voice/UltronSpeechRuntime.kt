package com.tarik.ultron.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.SystemClock
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.tanh

/** One process-wide offline Pocket TTS engine shared by chat, notifications and wake replies. */
object UltronSpeechRuntime {
  private const val ASSET_PACK = "ultron-pockettts-tr-fp32.zip"
  private const val PACK_DIR = "ultron-pockettts-tr-fp32"
  private const val SAMPLE_RATE = 24_000
  private const val MAX_ARCHIVE_ENTRIES = 32
  private const val MAX_EXTRACTED_BYTES = 1_500_000_000L

  @Volatile var isSpeaking: Boolean = false
    private set
  @Volatile private var engine: NativePocketTts? = null
  @Volatile private var voicePath: String? = null
  @Volatile private var currentTrack: AudioTrack? = null

  private val executor = Executors.newSingleThreadExecutor { runnable ->
    Thread(runnable, "UltronPocketTTS").apply { isDaemon = true }
  }
  private val pendingJobs = AtomicInteger(0)
  private val stopGeneration = AtomicInteger(0)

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
    val ticket = stopGeneration.get()
    pendingJobs.incrementAndGet()
    isSpeaking = true
    executor.execute {
      var audio: AudioTrack? = null
      try {
        check(ticket == stopGeneration.get()) { "Konuşma durduruldu." }
        val model = ensureEngine(context.applicationContext)
        check(ticket == stopGeneration.get()) { "Konuşma durduruldu." }
        val output = createAudioTrack()
        audio = output
        currentTrack = output
        output.play()
        val processor = UltronMetallicProcessor(SAMPLE_RATE)
        val writtenFrames = AtomicLong(0L)
        val normalized = TurkishTextNormalizer.normalize(cleaned)
        val success = model.synthesize(normalized, requireNotNull(voicePath), object : NativePocketTts.AudioSink {
          override fun onAudio(samples: FloatArray): Boolean {
            if (ticket != stopGeneration.get()) return false
            if (samples.isEmpty()) return true
            val shaped = processor.process(samples)
            var offset = 0
            while (offset < shaped.size) {
              if (ticket != stopGeneration.get()) return false
              val count = output.write(shaped, offset, shaped.size - offset, AudioTrack.WRITE_BLOCKING)
              if (count <= 0) return false
              offset += count
            }
            writtenFrames.addAndGet(shaped.size.toLong())
            return true
          }
        })
        check(success && ticket == stopGeneration.get()) { "Pocket TTS ses üretimi tamamlanamadı." }
        val total = writtenFrames.get()
        val playbackDeadline = SystemClock.elapsedRealtime() + (total * 1000L / SAMPLE_RATE) + 15_000L
        while (
          ticket == stopGeneration.get() &&
          output.playbackHeadPosition.toLong() < total &&
          SystemClock.elapsedRealtime() < playbackDeadline
        ) {
          SystemClock.sleep(8L)
        }
        check(ticket == stopGeneration.get()) { "Konuşma durduruldu." }
        check(output.playbackHeadPosition.toLong() >= total) { "Ses oynatma zaman aşımına uğradı." }
        onComplete()
      } catch (error: Throwable) {
        if (ticket == stopGeneration.get()) onError(error)
      } finally {
        try { audio?.pause() } catch (_: Exception) {}
        try { audio?.flush() } catch (_: Exception) {}
        try { audio?.release() } catch (_: Exception) {}
        if (currentTrack === audio) currentTrack = null
        if (pendingJobs.decrementAndGet() <= 0) isSpeaking = false
      }
    }
  }

  private fun createAudioTrack(): AudioTrack {
    val channel = AudioFormat.CHANNEL_OUT_MONO
    val encoding = AudioFormat.ENCODING_PCM_FLOAT
    val minimum = AudioTrack.getMinBufferSize(SAMPLE_RATE, channel, encoding)
    check(minimum > 0) { "Android ses çıkışı başlatılamadı." }
    val format = AudioFormat.Builder()
      .setSampleRate(SAMPLE_RATE)
      .setEncoding(encoding)
      .setChannelMask(channel)
      .build()
    val attributes = AudioAttributes.Builder()
      .setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
      .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
      .build()
    val track = AudioTrack.Builder()
      .setAudioAttributes(attributes)
      .setAudioFormat(format)
      .setBufferSizeInBytes(maxOf(minimum, SAMPLE_RATE * 4 / 2))
      .setTransferMode(AudioTrack.MODE_STREAM)
      .build()
    check(track.state == AudioTrack.STATE_INITIALIZED) { "Android ses çıkışı başlatılamadı." }
    return track
  }

  private fun ensureEngine(context: Context): NativePocketTts {
    engine?.let { return it }
    synchronized(this) {
      engine?.let { return it }
      val root = File(context.filesDir, PACK_DIR)
      if (!isValidPack(root)) {
        if (root.exists()) root.deleteRecursively()
        extractBundledPack(context, root)
      }
      val manifest = JSONObject(File(root, "manifest.json").readText(Charsets.UTF_8))
      val voices = manifest.optJSONArray("voices")
        ?: throw IllegalStateException("Türkçe ses paketi içinde ses listesi bulunamadı.")
      val selected = (0 until voices.length())
        .map { voices.getJSONObject(it) }
        .firstOrNull { it.optString("id") == "male_1" }
        ?: throw IllegalStateException("Türkçe male_1 ses dosyası pakette bulunamadı.")
      val selectedVoice = File(File(root, "voices"), selected.getString("file"))
      check(selectedVoice.isFile && selectedVoice.length() > 0L) { "male_1 ses dosyası eksik." }
      val models = File(root, "models")
      val loaded = NativePocketTts(
        models.absolutePath,
        File(root, "voices").absolutePath,
        manifest.optString("precision", "fp32"),
        manifest.optDouble("temperature", 0.3).toFloat(),
        manifest.optInt("lsdSteps", 1),
        manifest.optInt("threads", 4),
        150,
        50
      )
      voicePath = selectedVoice.absolutePath
      engine = loaded
      return loaded
    }
  }

  private fun isValidPack(root: File): Boolean {
    val required = listOf(
      "manifest.json",
      "models/mimi_encoder.onnx",
      "models/text_conditioner.onnx",
      "models/tokenizer.model",
      "models/flow_lm_main.onnx",
      "models/flow_lm_flow.onnx",
      "models/mimi_decoder.onnx",
      "voices/male_1.wav"
    )
    return required.all { path ->
      val file = File(root, path)
      file.isFile && file.length() > 0L
    }
  }

  private fun extractBundledPack(context: Context, destination: File) {
    val staging = File(context.filesDir, "$PACK_DIR.importing")
    staging.deleteRecursively()
    check(staging.mkdirs()) { "Türkçe ses modeli için klasör oluşturulamadı." }
    try {
      context.assets.open(ASSET_PACK).buffered().use { input ->
        java.util.zip.ZipInputStream(input).use { zip ->
          var entries = 0
          var totalBytes = 0L
          while (true) {
            val entry = zip.nextEntry ?: break
            entries++
            require(entries <= MAX_ARCHIVE_ENTRIES) { "Türkçe ses paketi beklenenden fazla dosya içeriyor." }
            val target = File(staging, entry.name)
            val rootPath = staging.canonicalPath + File.separator
            require(target.canonicalPath.startsWith(rootPath)) { "Ses paketi geçersiz dosya yolu içeriyor." }
            if (entry.isDirectory) {
              target.mkdirs()
            } else {
              target.parentFile?.mkdirs()
              FileOutputStream(target).use { output ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                  val count = zip.read(buffer)
                  if (count < 0) break
                  totalBytes += count
                  require(totalBytes <= MAX_EXTRACTED_BYTES) { "Türkçe ses paketi boyut sınırını aşıyor." }
                  output.write(buffer, 0, count)
                }
              }
            }
            zip.closeEntry()
          }
        }
      }
      check(isValidPack(staging)) { "ULTRON Türkçe ses paketi eksik veya bozuk." }
      if (destination.exists()) destination.deleteRecursively()
      check(staging.renameTo(destination)) { "Türkçe ses paketi uygulamaya yerleştirilemedi." }
    } catch (error: Throwable) {
      staging.deleteRecursively()
      throw IllegalStateException(
        "ULTRON Türkçe ses paketi APK içinde bulunamadı veya açılamadı. Model paketi oluşturulmadan bu sürüm çalışmaz.",
        error
      )
    }
  }

  fun stop() {
    stopGeneration.incrementAndGet()
    try { engine?.stop() } catch (_: Exception) {}
    try { currentTrack?.pause() } catch (_: Exception) {}
    try { currentTrack?.flush() } catch (_: Exception) {}
  }

  private class UltronMetallicProcessor(sampleRate: Int) {
    private var lowState = 0f
    private var previousInput = 0f
    private var previousResonance = 0f
    private val lowAlpha = (1.0 - exp(-2.0 * PI * 165.0 / sampleRate)).toFloat()
    private val normalizer = tanh(1.12f)

    fun process(input: FloatArray): FloatArray {
      val output = FloatArray(input.size)
      for (index in input.indices) {
        val sample = input[index].coerceIn(-1f, 1f)
        lowState += lowAlpha * (sample - lowState)
        val edge = sample - lowState
        val resonance = (edge - previousInput) + 0.62f * previousResonance
        previousInput = edge
        previousResonance = resonance
        val shaped = sample * 0.91f + lowState * 0.13f + resonance * 0.055f
        output[index] = (tanh(shaped * 1.12f) / normalizer).coerceIn(-1f, 1f)
      }
      return output
    }
  }
}
