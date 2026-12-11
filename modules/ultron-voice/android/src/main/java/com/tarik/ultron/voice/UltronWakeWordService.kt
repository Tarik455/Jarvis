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
import kotlin.concurrent.thread

class UltronWakeWordService : Service() {
  companion object {
    const val ACTION_WAKE = "com.tarik.ultron.voice.WAKE"
    const val ACTION_COMMAND = "com.tarik.ultron.voice.COMMAND"
    const val ACTION_STATUS = "com.tarik.ultron.voice.STATUS"
    private const val CHANNEL_ID = "ultron-wakeword"
    private const val NOTIFICATION_ID = 7310
    private const val SAMPLE_RATE = 16000
  }

  @Volatile private var running = false
  private var audioRecord: AudioRecord? = null
  private var worker: Thread? = null
  private var voskModel: Model? = null
  private var recognizer: Recognizer? = null

  override fun onBind(intent: Intent?): IBinder? = null

  override fun onCreate() {
    super.onCreate()
    createChannel()
  }

  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    if (intent?.action == "STOP") {
      stopSelf()
      return START_NOT_STICKY
    }
    if (running) return START_STICKY
    val notification = buildNotification("“Ultron” uyandırma kelimesi bekleniyor.")
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
      startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
    } else {
      startForeground(NOTIFICATION_ID, notification)
    }
    startRecognition()
    return START_STICKY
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
        broadcast(ACTION_STATUS, "Dinleme açık. “Ultron” dediğinde komutunu tanıyacağım.")
        val buffer = ByteArray(bufferSize)
        var awakened = false
        var commandStartedAt = 0L
        while (running && !Thread.currentThread().isInterrupted) {
          val count = recorder.read(buffer, 0, buffer.size)
          if (count <= 0) continue
          val current = recognizer ?: break
          val finalized = current.acceptWaveForm(buffer, count)
          if (!awakened) {
            val partial = JSONObject(current.partialResult).optString("partial", "").lowercase()
            if (Regex("(^|\\s)ultron($|\\s|[.!?,])").containsMatchIn(partial)) {
              awakened = true
              commandStartedAt = System.currentTimeMillis()
              current.reset()
              broadcast(ACTION_WAKE, "Ultron")
              updateNotification("Uyandı. Şimdi komutunu söyle.")
              broadcast(ACTION_STATUS, "Uyandırma kelimesi algılandı; komut bekleniyor.")
            }
          } else {
            if (finalized) {
              val spoken = JSONObject(current.result).optString("text", "").trim()
              if (spoken.isNotEmpty()) {
                val command = spoken.replace(Regex("(?i)^ultron[,. ]*"), "").trim()
                if (command.isNotEmpty()) {
                  broadcast(ACTION_COMMAND, command)
                  awakened = false
                  commandStartedAt = 0L
                  current.reset()
                  updateNotification("Komut alındı. “Ultron” uyandırma kelimesi bekleniyor.")
                  broadcast(ACTION_STATUS, "Komut tanındı. Yeniden uyandırma kelimesi bekleniyor.")
                }
              }
              current.reset()
            }
            if (System.currentTimeMillis() - commandStartedAt > 10000) {
              awakened = false
              commandStartedAt = 0L
              current.reset()
              updateNotification("Komut alınmadı. “Ultron” uyandırma kelimesi bekleniyor.")
              broadcast(ACTION_STATUS, "Komut alınmadı; uyandırma kelimesi bekleniyor.")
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
        broadcast(ACTION_STATUS, "Dinleme durdu.")
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
      }
    }
  }

  private fun broadcast(action: String, value: String) {
    val intent = Intent(action).setPackage(packageName)
    if (action == ACTION_COMMAND) intent.putExtra("text", value)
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
    // Android does not allow a microphone foreground service to force an activity
    // to the foreground. Tapping this persistent notification opens ULTRON's chat.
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
    running = false
    worker?.interrupt()
    try { audioRecord?.stop() } catch (_: Exception) {}
    audioRecord?.release()
    audioRecord = null
    super.onDestroy()
  }
}
