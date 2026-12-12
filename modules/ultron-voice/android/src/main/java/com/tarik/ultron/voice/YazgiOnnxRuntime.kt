package com.tarik.ultron.voice

import android.content.Context
import android.os.Process
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import org.json.JSONObject
import java.io.File
import java.nio.FloatBuffer
import java.nio.LongBuffer
import java.text.Normalizer
import java.util.Locale
import java.util.Random
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.max

/**
 * Native Yazgi male-02 inference: prefix -> talker KV -> residual predictor KV -> codec -> PCM.
 * All model weights stay on-device. No network calls are made by this class.
 */
internal class YazgiOnnxRuntime private constructor(private val root: File) : AutoCloseable {
  private val env = OrtEnvironment.getEnvironment()
  private val options = OrtSession.SessionOptions().apply {
    setIntraOpNumThreads(max(2, Runtime.getRuntime().availableProcessors() / 2))
    setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
  }
  private val prefix = env.createSession(File(root, "prefix_encoder.onnx").absolutePath, options)
  private val talker = env.createSession(File(root, "talker_kv.onnx").absolutePath, options)
  private val handoff = env.createSession(File(root, "handoff_projection.onnx").absolutePath, options)
  private val predictorEmbed = env.createSession(File(root, "predictor_code_embedding.onnx").absolutePath, options)
  private val predictor = env.createSession(File(root, "predictor_kv.onnx").absolutePath, options)
  private val frameEmbed = env.createSession(File(root, "frame_embedding.onnx").absolutePath, options)
  private val decoder = env.createSession(File(root, "codec_decoder.onnx").absolutePath, options)
  private val modelConfig = JSONObject(File(root, "model-config.json").readText()).getJSONObject("model")
  private val frontend = JSONObject(File(root, "text-frontend.json").readText())
  private val charIds = frontend.getJSONObject("char_to_id")
  private val refMeta = JSONObject(File(root, "male-02-reference.json").readText())
  private val refShape = refMeta.getJSONArray("shape")
  private val referenceCodes = LongArray(File(root, "male-02-reference-codes.i64").length().toInt() / 8).also { out ->
    File(root, "male-02-reference-codes.i64").inputStream().buffered().use { input ->
      val bytes = ByteArray(64 * 1024)
      var offset = 0
      while (true) {
        val n = input.read(bytes)
        if (n < 0) break
        var i = 0
        while (i + 7 < n && offset < out.size) {
          var value = 0L
          for (b in 0..7) value = value or ((bytes[i + b].toLong() and 0xffL) shl (8 * b))
          out[offset++] = value
          i += 8
        }
      }
    }
  }
  private val cancelled = AtomicBoolean(false)
  // Match Yazgı reference generation: temperature 0.8/top-k 50 for level 1,
  // temperature 0.3/unrestricted sampling for residual levels.
  private val samplingRandom = Random()
  private val dim = modelConfig.getInt("dim")
  private val heads = modelConfig.getInt("heads")
  private val layers = modelConfig.getInt("layers")
  private val codebook = modelConfig.getInt("codebook")
  private val predDim = modelConfig.getInt("pred_dim")
  private val predHeads = modelConfig.getInt("pred_heads")
  private val predLayers = modelConfig.getInt("pred_layers")
  private val talkerHeadDim = dim / heads
  private val predictorHeadDim = predDim / predHeads

  fun stop() { cancelled.set(true) }

  @Synchronized
  fun synthesize(text: String): FloatArray {
    cancelled.set(false)
    Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
    val ids = tokenize(text)
    require(ids.isNotEmpty()) { "Yazgı için metinde desteklenen Türkçe karakter bulunamadı." }
    require(refShape.length() == 1 || refShape.length() == 2) {
      "Yazgı male-02 referans kodlarının boyutu desteklenmiyor."
    }
    val refFrames = refShape.getInt(0)
    val refTensorShape = if (refShape.length() == 1) longArrayOf(1, refFrames.toLong())
      else longArrayOf(1, refFrames.toLong(), refShape.getInt(1).toLong())
    val expectedReferenceValues = refTensorShape.fold(1L) { total, value -> total * value }
    require(referenceCodes.size.toLong() == expectedReferenceValues) {
      "Yazgı male-02 referans kodlarının dosya boyutu model bilgisiyle uyuşmuyor."
    }
    val validShape = longArrayOf(1, refFrames.toLong())
    val valid = Array(1) { BooleanArray(refFrames) { true } }
    val prefixResult = run(prefix, mapOf(
      "text_ids" to longTensor(ids.toLongArray(), longArrayOf(1, ids.size.toLong())),
      "text_len" to longTensor(longArrayOf(ids.size.toLong()), longArrayOf(1)),
      "ref_codes" to longTensor(referenceCodes, refTensorShape),
      "ref_valid" to boolTensor(valid, validShape)
    ))
    val prefixHidden = prefixResult.floats("prefix_with_bos")
    val prefixLength = prefixResult.longs("prefix_len").first().toInt()
    require(prefixLength > 0 && prefixHidden.size == prefixLength * dim) { "Yazgı prefix modeli beklenmeyen boyutta çıktı üretti." }

    var talkerK = FloatArray(layers * heads * 0 * talkerHeadDim)
    var talkerV = FloatArray(talkerK.size)
    var talkerLength = 0
    val prefixMask = Array(1) { Array(1) { Array(prefixLength) { row -> BooleanArray(prefixLength) { col -> col <= row } } } }
    val prefill = run(talker, mapOf(
      "hidden" to floatTensor(prefixHidden, longArrayOf(1, prefixLength.toLong(), dim.toLong())),
      "positions" to longTensor(LongArray(prefixLength) { it.toLong() }, longArrayOf(1, prefixLength.toLong())),
      "attention_mask" to boolTensor(prefixMask, longArrayOf(1, 1, prefixLength.toLong(), prefixLength.toLong())),
      "past_key" to floatTensor(talkerK, longArrayOf(layers.toLong(), 1, heads.toLong(), 0, talkerHeadDim.toLong())),
      "past_value" to floatTensor(talkerV, longArrayOf(layers.toLong(), 1, heads.toLong(), 0, talkerHeadDim.toLong()))
    ))
    talkerK = prefill.floats("present_key")
    talkerV = prefill.floats("present_value")
    talkerLength = prefixLength
    val prefillHidden = prefill.floats("hidden_out")
    cachedLastHidden = prefillHidden.copyOfRange((prefixLength - 1) * dim, prefixLength * dim)
    var firstLogits = prefill.floats("first_logits")
    val logitsWidth = firstLogits.size / prefixLength
    var firstCode = sampleLogits(firstLogits, (prefixLength - 1) * logitsWidth, logitsWidth, 0.8f, 50)
    val frames = ArrayList<LongArray>()
    // Keep the same text-dependent generation limit as upstream Yazgı TTS.
    val maxFrames = 40 + 2 * ids.size
    while (frames.size < maxFrames && firstCode < codebook && !cancelled.get()) {
      val frameCodes = LongArray(16)
      frameCodes[0] = firstCode.toLong()
      var predK = FloatArray(predLayers * predHeads * 0 * predictorHeadDim)
      var predV = FloatArray(predK.size)
      var predLength = 0
      val seed = run(predictor, mapOf(
        "hidden" to floatTensor(handoffVector(), longArrayOf(1, 1, predDim.toLong())),
        "positions" to longTensor(longArrayOf(0), longArrayOf(1, 1)),
        "attention_mask" to boolTensor(Array(1) { Array(1) { arrayOf(booleanArrayOf(true)) } }, longArrayOf(1, 1, 1, 1)),
        "past_key" to floatTensor(predK, longArrayOf(predLayers.toLong(), 1, predHeads.toLong(), 0, predictorHeadDim.toLong())),
        "past_value" to floatTensor(predV, longArrayOf(predLayers.toLong(), 1, predHeads.toLong(), 0, predictorHeadDim.toLong()))
      ))
      predK = seed.floats("present_key")
      predV = seed.floats("present_value")
      predLength = 1
      for (level in 0 until 15) {
        if (cancelled.get()) break
        val embedding = run(predictorEmbed, mapOf(
          "previous_code" to longTensor(longArrayOf(frameCodes[level]), longArrayOf(1)),
          "level_index" to longTensor(longArrayOf(level.toLong()), longArrayOf(1))
        )).floats("predictor_embedding")
        val total = predLength + 1
        val step = run(predictor, mapOf(
          "hidden" to floatTensor(embedding, longArrayOf(1, 1, predDim.toLong())),
          "positions" to longTensor(longArrayOf(predLength.toLong()), longArrayOf(1, 1)),
          "attention_mask" to boolTensor(Array(1) { Array(1) { arrayOf(BooleanArray(total) { true }) } }, longArrayOf(1, 1, 1, total.toLong())),
          "past_key" to floatTensor(predK, longArrayOf(predLayers.toLong(), 1, predHeads.toLong(), predLength.toLong(), predictorHeadDim.toLong())),
          "past_value" to floatTensor(predV, longArrayOf(predLayers.toLong(), 1, predHeads.toLong(), predLength.toLong(), predictorHeadDim.toLong()))
        ))
        val allLogits = step.floats("all_head_logits")
        val codeWidth = allLogits.size / 16
        frameCodes[level + 1] = sampleLogits(allLogits, level * codeWidth, codeWidth, 0.3f, 0).toLong()
        predK = step.floats("present_key")
        predV = step.floats("present_value")
        predLength = total
      }
      if (cancelled.get()) break
      frames.add(frameCodes)
      val embedded = run(frameEmbed, mapOf(
        "frame_codes" to longTensor(frameCodes, longArrayOf(1, 16))
      )).floats("frame_embedding")
      val nextLength = talkerLength + 1
      val talkerStep = run(talker, mapOf(
        "hidden" to floatTensor(embedded, longArrayOf(1, 1, dim.toLong())),
        "positions" to longTensor(longArrayOf(talkerLength.toLong()), longArrayOf(1, 1)),
        "attention_mask" to boolTensor(Array(1) { Array(1) { arrayOf(BooleanArray(nextLength) { true }) } }, longArrayOf(1, 1, 1, nextLength.toLong())),
        "past_key" to floatTensor(talkerK, longArrayOf(layers.toLong(), 1, heads.toLong(), talkerLength.toLong(), talkerHeadDim.toLong())),
        "past_value" to floatTensor(talkerV, longArrayOf(layers.toLong(), 1, heads.toLong(), talkerLength.toLong(), talkerHeadDim.toLong()))
      ))
      talkerK = talkerStep.floats("present_key")
      talkerV = talkerStep.floats("present_value")
      talkerLength = nextLength
      cachedLastHidden = talkerStep.floats("hidden_out")
      firstLogits = talkerStep.floats("first_logits")
      firstCode = sampleLogits(firstLogits, 0, firstLogits.size, 0.8f, 50)
    }
    if (cancelled.get()) throw java.util.concurrent.CancellationException("Yazgı ses üretimi iptal edildi.")
    require(frames.isNotEmpty()) { "Yazgı ses modeli boş çıktı üretti." }
    val codecCodes = LongArray(16 * frames.size)
    for (t in frames.indices) for (level in 0 until 16) codecCodes[level * frames.size + t] = frames[t][level]
    return run(decoder, mapOf(
      "codec_codes" to longTensor(codecCodes, longArrayOf(1, 16, frames.size.toLong()))
    )).floats("audio_24khz")
  }

  private fun handoffVector(): FloatArray {
    // Project the latest talker hidden state, not the code logits, into predictor space.
    val lastHidden = cachedLastHidden
    require(lastHidden.size == dim) { "Yazgı talker hidden durumu beklenen boyutta değil." }
    return run(handoff, mapOf("talker_hidden" to floatTensor(lastHidden, longArrayOf(1, dim.toLong()))))
      .floats("handoff")
  }

  private var cachedLastHidden = FloatArray(0)

  private fun tokenize(input: String): List<Long> {
    val normalized = Normalizer.normalize(input, Normalizer.Form.NFC)
      .lowercase(Locale("tr", "TR")).replace(Regex("\\s+"), " ").trim()
    val out = ArrayList<Long>()
    for (char in normalized) {
      val key = char.toString()
      if (charIds.has(key)) out.add(charIds.getInt(key).toLong())
    }
    return out
  }

  /**
   * Mirrors yazgi_tts.model.sample(): temperature scaling, optional top-k,
   * then categorical sampling. Greedy argmax at every codec level collapses
   * the learned residual-code distribution and can decode as broadband hiss.
   */
  private fun sampleLogits(values: FloatArray, offset: Int, count: Int, temperature: Float, topK: Int): Int {
    require(offset >= 0 && count > 0 && offset + count <= values.size) {
      "Yazgı logits çıktısının boyutu geçersiz."
    }
    require(temperature > 0f && temperature.isFinite()) { "Yazgı örnekleme sıcaklığı geçersiz." }

    val candidates = (0 until count)
      .filter { values[offset + it].isFinite() }
      .sortedByDescending { values[offset + it] }
      .let { ranked -> if (topK > 0) ranked.take(minOf(topK, ranked.size)) else ranked }
    require(candidates.isNotEmpty()) { "Yazgı logits çıktısında geçerli değer bulunamadı." }

    val maxLogit = values[offset + candidates.first()].toDouble() / temperature.toDouble()
    val weights = DoubleArray(candidates.size)
    var total = 0.0
    for (i in candidates.indices) {
      val scaled = values[offset + candidates[i]].toDouble() / temperature.toDouble()
      val weight = kotlin.math.exp(scaled - maxLogit)
      weights[i] = weight
      total += weight
    }
    require(total.isFinite() && total > 0.0) { "Yazgı örnekleme dağılımı geçersiz." }

    var draw = samplingRandom.nextDouble() * total
    for (i in candidates.indices) {
      draw -= weights[i]
      if (draw <= 0.0) return candidates[i]
    }
    return candidates.last()
  }

  private fun longTensor(data: LongArray, shape: LongArray) =
    OnnxTensor.createTensor(env, LongBuffer.wrap(data), shape)
  private fun floatTensor(data: FloatArray, shape: LongArray) =
    OnnxTensor.createTensor(env, FloatBuffer.wrap(data), shape)
  private fun boolTensor(data: Any, shape: LongArray): OnnxTensor {
    // ONNX Runtime infers BOOL tensor dimensions from the nested BooleanArray.
    val tensor = OnnxTensor.createTensor(env, data)
    if (!tensor.info.shape.contentEquals(shape)) {
      val actual = tensor.info.shape.joinToString("x")
      tensor.close()
      throw IllegalArgumentException("Yazgı maske boyutu uyuşmuyor: beklenen ${shape.joinToString("x")}, gelen $actual")
    }
    return tensor
  }

  private fun run(session: OrtSession, inputs: Map<String, OnnxTensor>): TensorOutputs {
    try {
      session.run(inputs).use { result ->
        val values = HashMap<String, Any>()
        for (name in listOf("prefix_with_bos", "prefix_len", "present_key", "present_value",
          "first_logits", "hidden_out", "handoff", "predictor_embedding", "all_head_logits", "frame_embedding", "audio_24khz")) {
          val value = result.get(name)
          if (value.isPresent) {
            val tensor = value.get() as OnnxTensor
            if (tensor.info.type.toString().contains("INT64")) values[name] = tensor.longBuffer()
            else values[name] = tensor.floatBuffer()
          }
        }
        return TensorOutputs(values)
      }
    } finally {
      inputs.values.forEach { it.close() }
    }
  }

  private fun OnnxTensor.floatBuffer(): FloatArray {
    val buffer = this.getFloatBuffer()
    return FloatArray(buffer.remaining()).also { buffer.get(it) }
  }
  private fun OnnxTensor.longBuffer(): LongArray {
    val buffer = this.getLongBuffer()
    return LongArray(buffer.remaining()).also { buffer.get(it) }
  }

  private class TensorOutputs(private val values: Map<String, Any>) {
    fun floats(name: String): FloatArray = values[name] as? FloatArray
      ?: throw IllegalStateException("Yazgı ONNX çıktısı eksik: $name")
    fun longs(name: String): LongArray = values[name] as? LongArray
      ?: throw IllegalStateException("Yazgı ONNX çıktısı eksik: $name")
  }

  @Synchronized
  override fun close() {
    listOf(prefix, talker, handoff, predictorEmbed, predictor, frameEmbed, decoder).forEach { try { it.close() } catch (_: Exception) {} }
    options.close()
  }

  companion object {
    @Volatile private var instance: YazgiOnnxRuntime? = null
    fun get(context: Context): YazgiOnnxRuntime {
      val app = context.applicationContext
      val existing = instance
      if (existing != null) return existing
      synchronized(this) {
        val current = instance
        if (current != null) return current
        if (!YazgiModelPack.isInstalled(app)) throw IllegalStateException("Yazgı model paketi kurulu değil.")
        val created = YazgiOnnxRuntime(File(app.filesDir, "yazgi-onnx"))
        instance = created
        return created
      }
    }
    fun stopCurrent() { instance?.stop() }
    fun shutdown() { synchronized(this) { instance?.close(); instance = null } }
  }
}
