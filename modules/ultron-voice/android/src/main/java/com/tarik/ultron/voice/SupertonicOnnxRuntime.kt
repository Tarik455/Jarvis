package com.tarik.ultron.voice

import android.content.Context
import com.k2fsa.sherpa.onnx.GenerationConfig
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsSupertonicModelConfig
import java.io.File

/** Supertonic 3 multilingual CPU TTS. Male #02 is M2, speaker id 6. */
internal object SupertonicOnnxRuntime {
  private const val SPEAKER_ID_M2 = 6
  private const val NUM_STEPS = 5
  private const val THREADS = 4

  @Volatile private var engine: OfflineTts? = null
  private var loadedDirectory: String? = null

  @Synchronized
  private fun getEngine(context: Context): OfflineTts {
    val directory = SupertonicModelPack.modelDirectory(context).absolutePath
    val current = engine
    if (current != null && loadedDirectory == directory) return current

    current?.release()
    fun path(name: String) = File(directory, name).absolutePath
    val config = OfflineTtsConfig(
      model = OfflineTtsModelConfig(
        supertonic = OfflineTtsSupertonicModelConfig(
          durationPredictor = path("duration_predictor.int8.onnx"),
          textEncoder = path("text_encoder.int8.onnx"),
          vectorEstimator = path("vector_estimator.int8.onnx"),
          vocoder = path("vocoder.int8.onnx"),
          ttsJson = path("tts.json"),
          unicodeIndexer = path("unicode_indexer.bin"),
          voiceStyle = path("voice.bin")
        ),
        numThreads = THREADS,
        provider = "cpu"
      )
    )
    return OfflineTts(config = config).also {
      engine = it
      loadedDirectory = directory
    }
  }

  @Synchronized
  fun synthesize(context: Context, text: String): Pair<FloatArray, Int> {
    require(SupertonicModelPack.isInstalled(context)) {
      "Supertonic model paketi kurulu değil."
    }
    val audio = getEngine(context).generateWithConfig(
      text,
      GenerationConfig(
        speed = context.getSharedPreferences("ultron_notification_prefs", Context.MODE_PRIVATE)
          .getFloat("ultron_speech_rate", 1.0f).coerceIn(0.7f, 1.3f),
        sid = SPEAKER_ID_M2,
        numSteps = NUM_STEPS,
        extra = mapOf("lang" to "tr")
      )
    )
    val samples = audio.samples
    require(samples.isNotEmpty()) { "Supertonic boş ses verisi üretti." }
    return samples to audio.sampleRate
  }

  @Synchronized
  fun shutdown() {
    engine?.release()
    engine = null
    loadedDirectory = null
  }
}
