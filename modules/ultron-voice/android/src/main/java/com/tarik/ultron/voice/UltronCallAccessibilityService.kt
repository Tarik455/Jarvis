package com.tarik.ultron.voice

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import java.util.Locale

class UltronCallAccessibilityService : AccessibilityService() {
  companion object {
    @Volatile private var instance: UltronCallAccessibilityService? = null
    private val supportedPackages = setOf(
      "com.samsung.android.dialer",
      "com.samsung.android.incallui",
      "com.google.android.dialer",
      "com.android.dialer"
    )

    fun performCallAction(action: String): Boolean =
      instance?.clickCallAction(action) ?: false
  }

  private var lastPromptKey = ""
  private var lastPromptAt = 0L

  override fun onServiceConnected() {
    super.onServiceConnected()
    instance = this
  }

  override fun onAccessibilityEvent(event: AccessibilityEvent?) {
    if (event == null) return
    val packageName = event.packageName?.toString() ?: return
    if (packageName !in supportedPackages) {
      lastPromptKey = ""
      return
    }
    val root = rootInActiveWindow ?: return
    val visibleText = mutableListOf<String>()
    collectVisibleText(root, visibleText)
    val screenText = visibleText.joinToString(" ").lowercase(Locale("tr", "TR"))
    val hasAnswer = findActionNode(root, "accept") != null
    val hasReject = findActionNode(root, "reject") != null
    val incomingWords = Regex("(?i)(incoming call|gelen arama|arama geliyor|gelen çağrı)")
    val incoming = incomingWords.containsMatchIn(screenText) || (hasAnswer && hasReject)
    if (!incoming) {
      lastPromptKey = ""
      return
    }

    val caller = visibleText.firstOrNull { value ->
      val normalized = value.lowercase(Locale("tr", "TR"))
      value.isNotBlank() && !Regex("(?i)(incoming|gelen|arama|call|answer|accept|decline|reject|cevapla|yanıtla|reddet|kapat|aç)").containsMatchIn(normalized)
    }?.take(80) ?: "Bilinmeyen bir numara"
    val promptKey = packageName + ":" + caller
    val now = System.currentTimeMillis()
    if (promptKey == lastPromptKey && now - lastPromptAt < 45000L) return
    lastPromptKey = promptKey
    lastPromptAt = now

    sendBroadcast(
      Intent(UltronNotificationListenerService.ACTION_INCOMING_CALL)
        .setPackage(this.packageName)
        .putExtra("title", caller)
        .putExtra("text", screenText.take(240))
        .putExtra("hasAnswerAction", hasAnswer)
        .putExtra("hasRejectAction", hasReject)
    )
  }

  private fun collectVisibleText(node: AccessibilityNodeInfo, output: MutableList<String>) {
    node.text?.toString()?.trim()?.takeIf { it.isNotBlank() }?.let(output::add)
    node.contentDescription?.toString()?.trim()?.takeIf { it.isNotBlank() }?.let(output::add)
    for (index in 0 until node.childCount) {
      node.getChild(index)?.let { child -> collectVisibleText(child, output) }
    }
  }

  private fun findActionNode(root: AccessibilityNodeInfo, action: String): AccessibilityNodeInfo? {
    val accepted = if (action == "accept") {
      listOf("answer", "accept", "cevapla", "yanıtla", "yanitla", "aç", "ac")
    } else {
      listOf("decline", "reject", "reddet", "kapat")
    }
    val ownText = listOfNotNull(root.text?.toString(), root.contentDescription?.toString())
      .joinToString(" ").lowercase(Locale("tr", "TR"))
    if (accepted.any { ownText.contains(it) }) return root
    for (index in 0 until root.childCount) {
      val found = root.getChild(index)?.let { findActionNode(it, action) }
      if (found != null) return found
    }
    return null
  }

  private fun clickCallAction(action: String): Boolean {
    val root = rootInActiveWindow ?: return false
    var node: AccessibilityNodeInfo? = findActionNode(root, action) ?: return false
    while (node != null) {
      if (node.isClickable) return node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
      node = node.parent
    }
    return false
  }

  override fun onInterrupt() {}

  override fun onDestroy() {
    if (instance === this) instance = null
    super.onDestroy()
  }
}
