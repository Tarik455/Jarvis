package com.tarik.ultron.voice

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import java.io.File
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

class UltronWakeWordService : Service() {
  companion object {
    const val ACTION_WAKE = "com.tarik.ultron.voice.WAKE"
    const val ACTION_COMMAND = "com.tarik.ultron.voice.COMMAND"
    const val ACTION_STATUS = "com.tarik.ultron.voice.STATUS"
    const val ACTION_PAUSE = "com.tarik.ultron.voice.PAUSE"
    const val ACTION_RESUME = "com.tarik.ultron.voice.RESUME"
    private const val CHANNEL_ID = "ultron-wakeword"
    private const val NOTIFICATION_ID = 7310
    private const val SAMPLE_RATE = 16000
    private const val SESSION_TIMEOUT_MS = 25000L
  }

  @Volatile private var running = false
  @Volatile private var pausedByApp = false
  @Volatile private var speaking = false
  @Volatile private var resetRecognizerRequested = false
  private var audioRecord: AudioRecord? = null
  private var worker: Thread? = null
  private var voskModel: Model? = null
  private var recognizer: Recognizer? = null

  override fun onBind(intent: Intent?): IBinder? = null

  override fun onCreate() {
    super.onCreate()
    getSharedPreferences("ultron_runtime_state", MODE_PRIVATE).edit().putBoolean("wake_word_active", false).apply()
    createChannel()
  }

  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    if (intent?.action == ACTION_PAUSE) { pausedByApp = true; return START_STICKY }
    if (intent?.action == ACTION_RESUME) { pausedByApp = false; resetRecognizerRequested = true; return START_STICKY }
    if (intent?.action == "STOP") {
      stopSelf()
      return START_NOT_STICKY
    }
    if (running) return START_STICKY
    val notification = buildNotification("“Hey, ULTRON” uyandırma kelimesi bekleniyor.")
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
      startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
    } else {
      startForeground(NOTIFICATION_ID, notification)
    }
    getSharedPreferences("ultron_runtime_state", MODE_PRIVATE).edit().putBoolean("wake_word_active", true).apply()
    startRecognition()
    return START_STICKY
  }

  fun setPausedByApp(paused: Boolean) {
    pausedByApp = paused
    if (!paused) resetRecognizerRequested = true
  }

  private fun isWakePhrase(raw: String): Boolean {
    val normalized = raw
      .lowercase(Locale("tr", "TR"))
      .replace(Regex("[^a-z0-9\\s]"), " ")
      .replace(Regex("\\s+"), " ")
      .trim()

    // Accept the requested casual Turkish call-outs as well as the original
    // wake phrase. Match complete phrases to avoid waking on unrelated words.
    val casualWakePhrases = listOf(
      "lan ultron",
      "naber ultron",
      "lan teneke",
      "naber teneke",
      "hey teneke"
    )
    if (casualWakePhrases.any { phrase ->
        Regex("(^|\\s)" + Regex.escape(phrase) + "($|\\s)").containsMatchIn(normalized)
      }) return true

    // Vosk can omit "hey" or approximate the final n in "Ultron".
    return Regex("(^|\\s)(hey\\s+)?ultron($|\\s)").containsMatchIn(normalized) ||
      Regex("(^|\\s)hey\\s+ultra(n)?($|\\s)").containsMatchIn(normalized)
  }

  private fun speakWakeReply() {
    speaking = true
    UltronSpeechRuntime.speak(
      applicationContext,
      "N'oldu?",
      onComplete = {
        resetRecognizerRequested = true
        speaking = false
      },
      onError = {
        resetRecognizerRequested = true
        speaking = false
      }
    )
  }

  private fun startRecognition() {
    running = true
    worker = thread(name = "UltronVoskAudio") {
      try {
        val modelDir = File(filesDir, "vosk-model-small-tr-0.3")
        voskModel = Model(modelDir.absolutePath)
        recognizer = Recognizer(voskModel, SAMPLE_RATE.toFloat())
        val minBuffer = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val bufferSize = maxOf(minBuffer, 4096)
        val recorder = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, bufferSize)
        if (recorder.state != AudioRecord.STATE_INITIALIZED) throw IllegalStateException("Mikrofon başlatılamadı.")
        audioRecord = recorder
        recorder.startRecording()
        broadcast(ACTION_STATUS, "Dinleme açık. “Hey, ULTRON” diyebilirsin.")
        val buffer = ByteArray(bufferSize)
        var awakened = false
        var sessionStartedAt = 0L
        var lastSpeechAt = 0L
        val sessionText = StringBuilder()
        while (running && !Thread.currentThread().isInterrupted) {
          val count = recorder.read(buffer, 0, buffer.size)
          if (count <= 0) continue
          val current = recognizer ?: break
          if (speaking || UltronSpeechRuntime.isSpeaking || pausedByApp) {
            resetRecognizerRequested = true
            continue
          }
          if (resetRecognizerRequested) {
            current.reset()
            resetRecognizerRequested = false
          }
          val finalized = current.acceptWaveForm(buffer, count)
          if (!awakened) {
            // Do not rely only on Vosk's partial hypothesis: short wake phrases
            // are sometimes emitted only as a finalized result after silence.
            val partial = JSONObject(current.partialResult).optString("partial", "")
            val finalText = if (finalized) JSONObject(current.result).optString("text", "") else ""
            val wakeDetected = isWakePhrase(partial) || isWakePhrase(finalText)
            if (finalized) current.reset()
            if (wakeDetected) {
              awakened = true
              sessionStartedAt = System.currentTimeMillis()
              current.reset()
              broadcast(ACTION_WAKE, "Hey, Ultron")
              updateNotification("ULTRON uyandı. Konuşabilirsin.")
              broadcast(ACTION_STATUS, "Uyandı; sesli yanıt veriyor ve komutunu bekliyor.")
              speakWakeReply()
            }
          } else {
            val now = System.currentTimeMillis()
            val partial = JSONObject(current.partialResult).optString("partial", "").trim()
            if (partial.isNotEmpty()) lastSpeechAt = now
            if (finalized) {
              val spoken = JSONObject(current.result).optString("text", "").trim()
              if (spoken.isNotEmpty()) {
                sessionText.append(' ').append(spoken)
                lastSpeechAt = now
              }
              current.reset()
            }
            // Vosk finalizes a phrase after detecting silence. Keep collecting
            // short finalized chunks, then submit the complete turn after 1.5s
            // of silence instead of sending fragments while the user is speaking.
            if (sessionText.isNotEmpty() && partial.isEmpty() && lastSpeechAt > 0L && now - lastSpeechAt >= 1500L) {
              val command = sessionText.toString().trim()
              sessionText.clear()
              if (command.isNotEmpty()) broadcast(ACTION_COMMAND, command)
              awakened = false
              sessionStartedAt = 0L
              lastSpeechAt = 0L
              current.reset()
              updateNotification("“Hey, ULTRON” uyandırma kelimesi bekleniyor.")
              broadcast(ACTION_STATUS, "Konuşma tamamlandı; yanıt hazırlanıyor.")
            }
            if (awakened && System.currentTimeMillis() - sessionStartedAt > SESSION_TIMEOUT_MS) {
              val command = sessionText.toString().trim()
              sessionText.clear()
              if (command.isNotEmpty()) broadcast(ACTION_COMMAND, command)
              awakened = false
              sessionStartedAt = 0L
              lastSpeechAt = 0L
              current.reset()
              updateNotification("“Hey, ULTRON” uyandırma kelimesi bekleniyor.")
              broadcast(ACTION_STATUS, "Konuşma oturumu sona erdi; uyandırma kelimesi bekleniyor.")
            }
          }
        }
      } catch (error: Exception) {
        broadcast(ACTION_STATUS, error.message ?: "Ses tanıma başlatılamadı.")
      } finally {
        running = false
        try { audioRecord?.stop() } catch (_: Exception) {}
        audioRecord?.release()
        audioRecord = null
        recognizer?.close()
        recognizer = null
        voskModel?.close()
        voskModel = null
        getSharedPreferences("ultron_runtime_state", MODE_PRIVATE).edit().putBoolean("wake_word_active", false).apply()
        broadcast(ACTION_STATUS, "Dinleme durdu.")
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
      }
    }
  }

  private fun broadcast(action: String, value: String) {
    val intent = Intent(action).setPackage(packageName)
    if (action == ACTION_COMMAND) {
      intent.putExtra("text", value)
      getSharedPreferences("ultron_runtime_state", MODE_PRIVATE).edit()
        .putString("pending_wake_command", value).apply()
      updateNotification("Komutun hazır. Yanıt için ULTRON'u aç.")
    }
    if (action == ACTION_STATUS) intent.putExtra("status", value)
    sendBroadcast(intent)
  }

  private fun createChannel() {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
      val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
      manager.createNotificationChannel(NotificationChannel(CHANNEL_ID, "ULTRON uyandırma", NotificationManager.IMPORTANCE_LOW))
    }
  }

  private fun buildNotification(message: String): Notification {
    val stopIntent = Intent(this, UltronWakeWordService::class.java).setAction("STOP")
    val stopPending = PendingIntent.getService(this, 1, stopIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    val launchIntent = packageManager.getLaunchIntentForPackage(packageName)?.apply {
      addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
      putExtra("ultron_open_chat", true)
    }
    val openChatPending = launchIntent?.let {
      PendingIntent.getActivity(this, 2, it, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }
    return NotificationCompat.Builder(this, CHANNEL_ID)
      .setSmallIcon(applicationInfo.icon)
      .setContentTitle("ULTRON sesli etkinleştirme")
      .setContentText(message)
      .setContentIntent(openChatPending)
      .setOngoing(true)
      .addAction(0, "Durdur", stopPending)
      .build()
  }

  private fun updateNotification(message: String) {
    val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    manager.notify(NOTIFICATION_ID, buildNotification(message))
  }

  override fun onDestroy() {
    getSharedPreferences("ultron_runtime_state", MODE_PRIVATE).edit().putBoolean("wake_word_active", false).apply()
    running = false
    worker?.interrupt()
    try { audioRecord?.stop() } catch (_: Exception) {}
    audioRecord?.release()
    audioRecord = null
    super.onDestroy()
  }
}
