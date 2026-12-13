package com.masterchief.v2.screen

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.os.Bundle
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import kotlin.coroutines.resume

/**
 * Master Chief's hands: reads what's on screen as a numbered list of elements and operates
 * any app — tap, type, scroll, back/home — like a person would. Every action is followed by
 * a fresh look at the screen so the AI can check the step worked before the next one.
 */
class ScreenControl : AccessibilityService() {

    @Volatile private var lastEvent = 0L

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        overlay = MissionOverlay(this)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event?.packageName == packageName) return
        lastEvent = System.currentTimeMillis()
    }

    override fun onInterrupt() {}

    override fun onDestroy() {
        overlay?.hide()
        overlay = null
        if (instance === this) instance = null
        super.onDestroy()
    }

    // ---------------- reading the screen ----------------

    private data class El(val n: Int, val node: AccessibilityNodeInfo, val bounds: Rect, val label: String)

    private var elements: List<El> = emptyList()
    private var screenW = 1080
    private var screenH = 2400

    private fun activeRoot(): AccessibilityNodeInfo? {
        rootInActiveWindow?.takeIf { it.packageName != packageName }?.let { return it }
        // Our own overlay can be "active": use the top application window instead.
        return windows.filter { it.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION }
            .mapNotNull { it.root }.firstOrNull { it.packageName != packageName } ?: rootInActiveWindow
    }

    fun currentPackage(): String = activeRoot()?.packageName?.toString().orEmpty()

    private fun appLabel(pkg: String): String = runCatching {
        @Suppress("DEPRECATION")
        packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
    }.getOrDefault(pkg)

    private fun clean(s: CharSequence?) = s?.toString()?.replace(Regex("\\s+"), " ")?.trim().orEmpty()

    private fun ownText(n: AccessibilityNodeInfo): String {
        val t = clean(n.text)
        val d = clean(n.contentDescription)
        val h = if (android.os.Build.VERSION.SDK_INT >= 26) clean(n.hintText) else ""
        return listOf(t, d.takeIf { it != t }, h.takeIf { it.isNotEmpty() && it != t }?.let { "hint: $it" })
            .filterNot { it.isNullOrEmpty() }.joinToString(" · ")
    }

    private fun childText(n: AccessibilityNodeInfo, depth: Int = 0): String {
        if (depth > 3) return ""
        val parts = mutableListOf<String>()
        for (i in 0 until n.childCount) {
            val c = n.getChild(i) ?: continue
            val own = ownText(c)
            if (own.isNotEmpty()) parts += own else childText(c, depth + 1).takeIf { it.isNotEmpty() }?.let { parts += it }
            if (parts.joinToString(" ").length > 120) break
        }
        return parts.joinToString(" ").take(120)
    }

    private fun kind(n: AccessibilityNodeInfo): String {
        val c = n.className?.toString()?.substringAfterLast('.') ?: "View"
        return when {
            n.isEditable -> "TextField"
            n.isCheckable -> if (c.contains("Switch")) "Switch" else "Checkbox"
            c.contains("Button") -> "Button"
            c.contains("Image") && n.isClickable -> "IconButton"
            c.contains("Image") -> "Image"
            c.contains("Tab") -> "Tab"
            n.isScrollable -> "ScrollArea"
            n.isClickable -> "Item"
            else -> "Text"
        }
    }

    /** Takes a fresh snapshot and returns it as text the AI can act on. */
    fun describe(maxChars: Int = 3800): String {
        val root = activeRoot() ?: return "SCREEN: nothing readable (the screen may be locked, or this app blocks screen reading)."
        val r = Rect(); root.getBoundsInScreen(r)
        screenW = maxOf(r.width(), 1); screenH = maxOf(r.height(), 1)
        val out = mutableListOf<El>()
        fun walk(n: AccessibilityNodeInfo, depth: Int) {
            if (depth > 40 || out.size >= 120) return
            if (!n.isVisibleToUser) return
            val interactive = n.isClickable || n.isEditable || n.isCheckable || n.isScrollable || n.isLongClickable
            val own = ownText(n)
            if (interactive || own.isNotEmpty()) {
                val b = Rect(); n.getBoundsInScreen(b)
                if (b.width() > 2 && b.height() > 2) {
                    val label = when {
                        own.isNotEmpty() -> own
                        interactive -> childText(n).ifEmpty { n.viewIdResourceName?.substringAfterLast('/')?.replace('_', ' ')?.let { "id: $it" } ?: "" }
                        else -> ""
                    }
                    // Skip plain text that just repeats the label of the clickable parent already listed.
                    val dup = !interactive && out.lastOrNull()?.let { it.label.contains(own) && it.bounds.contains(b) } == true
                    if (!dup) out += El(out.size + 1, n, b, label)
                }
            }
            for (i in 0 until n.childCount) n.getChild(i)?.let { walk(it, depth + 1) }
        }
        walk(root, 0)
        elements = out
        val pkg = root.packageName?.toString().orEmpty()
        val sb = StringBuilder("SCREEN — app: ${appLabel(pkg)} ($pkg)\n")
        if (out.isEmpty()) sb.append("(no readable elements — use look_at_screen to see it)\n")
        for (e in out) {
            val n = e.node
            val where = when (e.bounds.centerY() * 3 / screenH) { 0 -> "top"; 1 -> "middle"; else -> "bottom" }
            val flags = buildList {
                if (n.isEditable) add(if (n.isPassword) "password field" else "editable")
                if (n.isFocused) add("focused")
                if (n.isCheckable) add(if (n.isChecked) "on" else "off")
                if (n.isScrollable) add("scrollable")
                if (n.isSelected) add("selected")
                if (!n.isEnabled) add("disabled")
            }
            val line = "[${e.n}] ${kind(n)} \"${e.label.take(90)}\" ($where${if (flags.isEmpty()) "" else ", " + flags.joinToString(", ")})\n"
            if (sb.length + line.length > maxChars) { sb.append("… (${out.size - e.n + 1} more; scroll or look_at_screen)\n"); break }
            sb.append(line)
        }
        return sb.toString().trim()
    }

    /** Waits until the app stops changing (or [maxMs]). */
    suspend fun settle(maxMs: Long = 2500, quietMs: Long = 450) {
        val start = System.currentTimeMillis()
        delay(250)
        while (System.currentTimeMillis() - start < maxMs) {
            if (System.currentTimeMillis() - lastEvent >= quietMs) return
            delay(120)
        }
    }

    // ---------------- acting ----------------

    private fun element(n: Int) = elements.firstOrNull { it.n == n }

    /** Finds an element by its visible text (exact first, then contains; clickable preferred). */
    fun findByText(text: String): Int? {
        if (elements.isEmpty()) describe()
        val q = text.trim().lowercase()
        val exact = elements.filter { it.label.lowercase() == q }
        val partial = elements.filter { it.label.lowercase().contains(q) }
        return (exact.firstOrNull { it.node.isClickable } ?: exact.firstOrNull()
            ?: partial.firstOrNull { it.node.isClickable } ?: partial.firstOrNull())?.n
    }

    fun labelOf(n: Int) = element(n)?.label

    /** The label/hint/id of a text field (by number, or the focused one), to tell search boxes from message boxes. */
    fun fieldLabel(n: Int?): String {
        val node = n?.let { element(it)?.node } ?: activeRoot()?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: return ""
        return listOf(ownText(node), node.viewIdResourceName.orEmpty()).joinToString(" ")
    }

    fun isSensitivePackage(): Boolean {
        val p = currentPackage().lowercase()
        return listOf("bank", "pay", "wallet", "finance", "money", "trading", "crypto", "binance", "coinbase", "invest", "loan", "credit").any { it in p }
    }

    private fun clickableAncestor(n: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        var c: AccessibilityNodeInfo? = n
        var d = 0
        while (c != null && d < 6) {
            if (c.isClickable) return c
            c = c.parent; d++
        }
        return null
    }

    suspend fun tap(n: Int, long: Boolean = false): Boolean {
        val e = element(n) ?: return false
        val target = clickableAncestor(e.node)
        val action = if (long) AccessibilityNodeInfo.ACTION_LONG_CLICK else AccessibilityNodeInfo.ACTION_CLICK
        val ok = runCatching { target?.performAction(action) == true }.getOrDefault(false)
        if (ok) return true
        return gesture(e.bounds.exactCenterX(), e.bounds.exactCenterY(), if (long) 700 else 60)
    }

    suspend fun tapAt(xFrac: Float, yFrac: Float): Boolean = gesture(xFrac * screenW, yFrac * screenH, 60)

    suspend fun type(n: Int?, text: String, submit: Boolean): String {
        val node = (n?.let { element(it)?.node }) ?: activeRoot()?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            ?: elements.firstOrNull { it.node.isEditable }?.node
            ?: return "No text field found. Tap the field first (or give its number)."
        if (node.isPassword) return "REFUSED: that's a password field — the user must type passwords themselves."
        runCatching { node.performAction(AccessibilityNodeInfo.ACTION_FOCUS); node.performAction(AccessibilityNodeInfo.ACTION_CLICK) }
        val args = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text) }
        val ok = node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        if (!ok) return "Couldn't type into that field."
        if (submit) {
            delay(200)
            val entered = runCatching { node.performAction(AccessibilityAction.ACTION_IME_ENTER.id) }.getOrDefault(false)
            if (!entered) return "Typed, but couldn't press Enter — tap the send/search button instead."
        }
        return "Typed."
    }

    suspend fun scroll(direction: String): Boolean {
        val forward = direction.lowercase() in setOf("down", "right", "forward", "next")
        val horizontal = direction.lowercase() in setOf("left", "right")
        val target = elements.filter { it.node.isScrollable }.maxByOrNull { it.bounds.width() * it.bounds.height() }?.node
        if (target != null) {
            val a = if (forward) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
            if (runCatching { target.performAction(a) }.getOrDefault(false)) return true
        }
        // Fallback: swipe like a finger.
        val (x1, y1, x2, y2) = if (horizontal) {
            if (forward) listOf(0.85f, 0.5f, 0.15f, 0.5f) else listOf(0.15f, 0.5f, 0.85f, 0.5f)
        } else {
            if (forward) listOf(0.5f, 0.72f, 0.5f, 0.28f) else listOf(0.5f, 0.28f, 0.5f, 0.72f)
        }
        return swipe(x1 * screenW, y1 * screenH, x2 * screenW, y2 * screenH)
    }

    fun press(button: String): Boolean = performGlobalAction(
        when (button.lowercase()) {
            "home" -> AccessibilityService.GLOBAL_ACTION_HOME
            "recents", "recent apps", "overview" -> AccessibilityService.GLOBAL_ACTION_RECENTS
            "notifications" -> AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS
            "quick_settings", "quick settings" -> AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS
            else -> AccessibilityService.GLOBAL_ACTION_BACK
        }
    )

    private suspend fun gesture(x: Float, y: Float, durationMs: Long): Boolean {
        val path = Path().apply { moveTo(x, y) }
        return dispatch(GestureDescription.StrokeDescription(path, 0, durationMs))
    }

    private suspend fun swipe(x1: Float, y1: Float, x2: Float, y2: Float): Boolean {
        val path = Path().apply { moveTo(x1, y1); lineTo(x2, y2) }
        return dispatch(GestureDescription.StrokeDescription(path, 0, 350))
    }

    private suspend fun dispatch(stroke: GestureDescription.StrokeDescription): Boolean {
        overlay?.passThrough(true) // our panel must not catch the finger
        return try {
            suspendCancellableCoroutine { cont ->
                val ok = dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), object : AccessibilityService.GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) { if (cont.isActive) cont.resume(true) }
                    override fun onCancelled(gestureDescription: GestureDescription?) { if (cont.isActive) cont.resume(false) }
                }, null)
                if (!ok && cont.isActive) cont.resume(false)
            }
        } finally {
            overlay?.passThrough(false)
        }
    }

    // ---------------- screenshot ----------------

    /** A JPEG of the screen for the vision model (null if the app blocks screenshots). */
    suspend fun screenshot(maxSide: Int = 1280): ByteArray? {
        overlay?.setVisible(false)
        delay(120)
        val bmp: Bitmap? = try {
            suspendCancellableCoroutine { cont ->
                takeScreenshot(Display.DEFAULT_DISPLAY, ContextCompat.getMainExecutor(this), object : AccessibilityService.TakeScreenshotCallback {
                    override fun onSuccess(result: AccessibilityService.ScreenshotResult) {
                        val hw = Bitmap.wrapHardwareBuffer(result.hardwareBuffer, result.colorSpace)
                        val sw = hw?.copy(Bitmap.Config.ARGB_8888, false)
                        result.hardwareBuffer.close()
                        if (cont.isActive) cont.resume(sw)
                    }
                    override fun onFailure(errorCode: Int) { if (cont.isActive) cont.resume(null) }
                })
            }
        } finally {
            overlay?.setVisible(true)
        }
        return bmp?.let { b ->
            withContext(Dispatchers.Default) {
                val scale = minOf(1f, maxSide.toFloat() / maxOf(b.width, b.height))
                val s = if (scale < 1f) Bitmap.createScaledBitmap(b, (b.width * scale).toInt(), (b.height * scale).toInt(), true) else b
                ByteArrayOutputStream().use { out -> s.compress(Bitmap.CompressFormat.JPEG, 80, out); out.toByteArray() }
            }
        }
    }

    companion object {
        @Volatile var instance: ScreenControl? = null
            private set
        @Volatile var overlay: MissionOverlay? = null
            private set
    }
}
