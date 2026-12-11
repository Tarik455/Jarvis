package com.tarik.ultron.voice

import androidx.annotation.Keep

/** JNI wrapper for the native PocketTTS.cpp streaming inference engine. */
@Keep
internal class NativePocketTts(
  modelsDir: String,
  voicesDir: String,
  precision: String,
  temperature: Float,
  lsdSteps: Int,
  threads: Int,
  sentencePauseMs: Int,
  maxTextTokens: Int
) : AutoCloseable {
  private var handle: Long = 0L

  init {
    System.loadLibrary("ultron_pockettts_jni")
    handle = nativeCreate(
      modelsDir, voicesDir, precision, temperature,
      lsdSteps, threads, sentencePauseMs, maxTextTokens
    )
    check(handle != 0L) { "ULTRON Pocket TTS modeli yüklenemedi." }
  }

  @Keep
  fun synthesize(text: String, voiceFile: String, sink: AudioSink): Boolean =
    handle != 0L && nativeSynthesize(handle, text, voiceFile, sink)

  fun stop() {
    if (handle != 0L) nativeStop(handle)
  }

  override fun close() {
    if (handle != 0L) {
      nativeDestroy(handle)
      handle = 0L
    }
  }

  @Keep
  interface AudioSink {
    @Keep
    fun onAudio(samples: FloatArray): Boolean
  }

  private external fun nativeCreate(
    modelsDir: String,
    voicesDir: String,
    precision: String,
    temperature: Float,
    lsdSteps: Int,
    threads: Int,
    sentencePauseMs: Int,
    maxTextTokens: Int
  ): Long

  private external fun nativeSynthesize(handle: Long, text: String, voiceFile: String, sink: AudioSink): Boolean
  private external fun nativeStop(handle: Long)
  private external fun nativeDestroy(handle: Long)
}
