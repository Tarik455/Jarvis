package com.tarik.ultron.voice

/** Small offline Turkish text normalizer for common dates, times, percentages and amounts. */
internal object TurkishTextNormalizer {
  private val units = arrayOf("sıfır", "bir", "iki", "üç", "dört", "beş", "altı", "yedi", "sekiz", "dokuz")
  private val tens = arrayOf("", "on", "yirmi", "otuz", "kırk", "elli", "altmış", "yetmiş", "seksen", "doksan")
  private val months = arrayOf("", "Ocak", "Şubat", "Mart", "Nisan", "Mayıs", "Haziran", "Temmuz", "Ağustos", "Eylül", "Ekim", "Kasım", "Aralık")
  private val scales = arrayOf("", "bin", "milyon", "milyar", "trilyon")

  fun normalize(input: String): String {
    var text = input.replace(Regex("\\s+"), " ").trim()
    text = Regex("(?<!\\d)(\\d{1,2})[./](\\d{1,2})[./](\\d{4})(?!\\d)").replace(text) { m ->
      val day = m.groupValues[1].toIntOrNull() ?: return@replace m.value
      val month = m.groupValues[2].toIntOrNull() ?: return@replace m.value
      val year = m.groupValues[3].toLongOrNull() ?: return@replace m.value
      if (day !in 1..31 || month !in 1..12) m.value
      else "${numberToWords(day.toLong())} ${months[month]} ${numberToWords(year)}"
    }
    text = Regex("(?<!\\d)([01]?\\d|2[0-3]):([0-5]\\d)(?!\\d)").replace(text) { m ->
      val hour = m.groupValues[1].toInt()
      val minute = m.groupValues[2].toInt()
      if (minute == 0) "saat ${numberToWords(hour.toLong())} tam"
      else "saat ${numberToWords(hour.toLong())} ${numberToWords(minute.toLong())}"
    }
    text = Regex("(?i)(?<![\\p{L}\\d])(\\d{1,3}(?:\\.\\d{3})*(?:,\\d{1,2})?)\\s*(TL|₺)(?![\\p{L}])").replace(text) { m ->
      val raw = m.groupValues[1]
      val parts = raw.replace(".", "").split(",", limit = 2)
      val lira = parts[0].toLongOrNull() ?: return@replace m.value
      val fraction = parts.getOrNull(1)?.padEnd(2, '0')?.toIntOrNull() ?: 0
      buildString {
        append(numberToWords(lira))
        append(" Türk lirası")
        if (fraction > 0) append(" ${numberToWords(fraction.toLong())} kuruş")
      }
    }
    text = Regex("%\\s*(\\d{1,9})").replace(text) { m ->
      "yüzde ${numberToWords(m.groupValues[1].toLong())}"
    }
    text = Regex("(?<![\\p{L}\\d])(\\d{1,9})(?![\\p{L}\\d])").replace(text) { m ->
      numberToWords(m.groupValues[1].toLongOrNull() ?: return@replace m.value)
    }
    return text
  }

  private fun numberToWords(value: Long): String {
    if (value == 0L) return "sıfır"
    if (value < 0L) return "eksi ${numberToWords(-value)}"
    var remaining = value
    var scaleIndex = 0
    val parts = ArrayList<String>()
    while (remaining > 0L && scaleIndex < scales.size) {
      val chunk = (remaining % 1000L).toInt()
      if (chunk > 0) {
        val words = if (scaleIndex == 1 && chunk == 1) "bin" else chunkToWords(chunk)
        val scaled = if (scaleIndex == 0 || (scaleIndex == 1 && chunk == 1)) words else "$words ${scales[scaleIndex]}"
        parts.add(0, scaled.trim())
      }
      remaining /= 1000L
      scaleIndex++
    }
    return if (remaining > 0L) value.toString() else parts.joinToString(" ")
  }

  private fun chunkToWords(value: Int): String {
    val parts = ArrayList<String>()
    val hundreds = value / 100
    val remainder = value % 100
    if (hundreds > 0) parts.add(if (hundreds == 1) "yüz" else "${units[hundreds]} yüz")
    val ten = remainder / 10
    val unit = remainder % 10
    if (ten > 0) parts.add(tens[ten])
    if (unit > 0) parts.add(units[unit])
    return parts.joinToString(" ")
  }
}
