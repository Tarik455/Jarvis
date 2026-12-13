package com.tarik.ultron.voice

import android.content.Context
import android.util.Log
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL

/** Downloads the official sherpa-onnx INT8 Supertonic 3 bundle once for offline use. */
object SupertonicModelPack {
  private const val TAG = "UltronSupertonic"
  private const val MODEL_DIR = "supertonic-3-tts"
  private const val ARCHIVE_URL =
    "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/sherpa-onnx-supertonic-3-tts-int8-2026-05-11.tar.bz2"

  private val requiredFiles = listOf(
    "duration_predictor.int8.onnx",
    "text_encoder.int8.onnx",
    "vector_estimator.int8.onnx",
    "vocoder.int8.onnx",
    "tts.json",
    "unicode_indexer.bin",
    "voice.bin"
  )

  @Synchronized
  fun isInstalled(context: Context): Boolean {
    val root = File(context.applicationContext.filesDir, MODEL_DIR)
    return requiredFiles.all { name ->
      File(root, name).let { it.isFile && it.length() > 1024L }
    }
  }

  fun modelDirectory(context: Context): File =
    File(context.applicationContext.filesDir, MODEL_DIR)

  @Synchronized
  fun install(context: Context): String {
    val app = context.applicationContext
    if (isInstalled(app)) return "Supertonic 3 hazır; çevrimdışı kullanılabilir."
    val archive = File(app.cacheDir, "supertonic-3-int8.tar.bz2")
    val staging = File(app.filesDir, "$MODEL_DIR-staging")
    if (staging.exists()) staging.deleteRecursively()
    if (!staging.mkdirs()) throw IllegalStateException("Supertonic geçici klasörü oluşturulamadı.")

    try {
      val connection = (URL(ARCHIVE_URL).openConnection() as HttpURLConnection).apply {
        connectTimeout = 30000
        readTimeout = 180000
        instanceFollowRedirects = true
        requestMethod = "GET"
      }
      try {
        val status = connection.responseCode
        if (status != HttpURLConnection.HTTP_OK) {
          throw IllegalStateException("Supertonic model sunucusu HTTP $status yanıtı verdi.")
        }
        connection.inputStream.use { input ->
          FileOutputStream(archive).use { output -> input.copyTo(output) }
        }
      } finally {
        connection.disconnect()
      }
      if (archive.length() < 50L * 1024L * 1024L) {
        throw IllegalStateException("Supertonic model arşivi eksik indirildi.")
      }

      TarArchiveInputStream(BZip2CompressorInputStream(archive.inputStream().buffered())).use { tar ->
        var entry = tar.nextTarEntry
        while (entry != null) {
          val rawParts = entry.name.replace('\\', '/').split('/').filter { it.isNotBlank() && it != "." }
          val parts = if (rawParts.firstOrNull()?.startsWith("sherpa-onnx-supertonic-3-tts") == true) {
            rawParts.drop(1)
          } else rawParts
          if (parts.isNotEmpty()) {
            val output = File(staging, parts.joinToString(File.separator))
            val rootPath = staging.canonicalPath + File.separator
            if (!output.canonicalPath.startsWith(rootPath)) {
              throw IllegalStateException("Supertonic arşivinde güvenli olmayan dosya yolu bulundu.")
            }
            if (entry.isDirectory) {
              output.mkdirs()
            } else {
              output.parentFile?.mkdirs()
              FileOutputStream(output).use { tar.copyTo(it) }
            }
          }
          entry = tar.nextTarEntry
        }
      }

      val missing = requiredFiles.filterNot { name ->
        File(staging, name).let { it.isFile && it.length() > 1024L }
      }
      if (missing.isNotEmpty()) {
        throw IllegalStateException("Supertonic model paketi eksik: ${missing.joinToString(", ")}")
      }

      val target = modelDirectory(app)
      if (target.exists()) target.deleteRecursively()
      if (!staging.renameTo(target)) throw IllegalStateException("Supertonic model paketi yerleştirilemedi.")
      Log.i(TAG, "Supertonic 3 INT8 model paketi indirildi ve doğrulandı.")
      return "Supertonic 3 indirildi ve doğrulandı. Artık internet olmadan kullanılabilir."
    } catch (error: Exception) {
      staging.deleteRecursively()
      throw error
    } finally {
      archive.delete()
    }
  }
}
