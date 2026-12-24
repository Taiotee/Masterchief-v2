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
        runCatching { com.masterchief.v2.auto.ScreenAccess.connected(this) }
        runCatching { com.masterchief.v2.auto.Presence.ensure(this, "screen control") }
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
        rememberField(node)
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

    // ---------------- sending a message ----------------

    @Volatile private var fieldId: String? = null
    private val fieldBounds = Rect()

    /** Remembers the box a message was typed into, so Send can be found beside it and checked afterwards. */
    private fun rememberField(node: AccessibilityNodeInfo) {
        fieldId = node.viewIdResourceName
        node.getBoundsInScreen(fieldBounds)
    }

    fun currentAppLabel(): String = appLabel(currentPackage())

    // ---------------- power menu ----------------

    fun openPowerMenu(): Boolean = performGlobalAction(AccessibilityService.GLOBAL_ACTION_POWER_DIALOG)

    /** Visible nodes in every window, system dialogs (like the power menu) included. */
    fun systemNodes(): List<AccessibilityNodeInfo> =
        windows.mapNotNull { runCatching { it.root }.getOrNull() }.filter { it.packageName != packageName }.flatMap { allNodes(it, 500) }

    fun labelOfNode(n: AccessibilityNodeInfo): String = (clean(n.text) + " " + clean(n.contentDescription)).trim()

    suspend fun clickNode(n: AccessibilityNodeInfo): Boolean {
        val ok = runCatching { clickableAncestor(n)?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true }.getOrDefault(false)
        if (ok) return true
        val b = boundsOf(n)
        return gesture(b.exactCenterX(), b.exactCenterY(), 60)
    }

    /** Drags from the node's centre in a direction, far enough to complete a "slide to power off" control. */
    suspend fun dragNode(n: AccessibilityNodeInfo, direction: String): Boolean {
        val b = boundsOf(n)
        val d = displaySize()
        val x = b.exactCenterX(); val y = b.exactCenterY()
        val path = Path().apply {
            moveTo(x, y)
            when (direction) {
                "up" -> lineTo(x, (y - d.y * 0.6f).coerceAtLeast(5f))
                "left" -> lineTo(5f, y)
                "right" -> lineTo(d.x - 5f, y)
                else -> lineTo(x, (y + d.y * 0.6f).coerceAtMost(d.y - 5f))
            }
        }
        return dispatch(GestureDescription.StrokeDescription(path, 0, 650))
    }

    suspend fun dragDisplayFraction(x: Float, y: Float, direction: String): Boolean {
        val d = displaySize()
        val px = x * d.x; val py = y * d.y
        val path = Path().apply {
            moveTo(px, py)
            when (direction) {
                "up" -> lineTo(px, (py - d.y * 0.6f).coerceAtLeast(5f))
                "left" -> lineTo(5f, py)
                "right" -> lineTo(d.x - 5f, py)
                else -> lineTo(px, (py + d.y * 0.6f).coerceAtMost(d.y - 5f))
            }
        }
        return dispatch(GestureDescription.StrokeDescription(path, 0, 650))
    }

    private fun allNodes(root: AccessibilityNodeInfo, limit: Int = 800): List<AccessibilityNodeInfo> {
        val out = ArrayList<AccessibilityNodeInfo>()
        val stack = ArrayDeque<Pair<AccessibilityNodeInfo, Int>>()
        stack.add(root to 0)
        while (stack.isNotEmpty() && out.size < limit) {
            val (n, d) = stack.removeLast()
            if (!n.isVisibleToUser) continue
            out += n
            if (d < 50) for (i in n.childCount - 1 downTo 0) n.getChild(i)?.let { stack.add(it to d + 1) }
        }
        return out
    }

    private fun boundsOf(n: AccessibilityNodeInfo) = Rect().also { n.getBoundsInScreen(it) }

    /** The message box: the one typed into (by id or place), else the focused field, else the lowest text field. */
    fun messageField(): AccessibilityNodeInfo? {
        val root = activeRoot() ?: return null
        fieldId?.let { id ->
            runCatching { root.findAccessibilityNodeInfosByViewId(id) }.getOrNull()
                ?.firstOrNull { it.isEditable && it.isVisibleToUser }?.let { return it }
        }
        val editables = allNodes(root).filter { it.isEditable && !it.isPassword }
        if (!fieldBounds.isEmpty) editables.firstOrNull { Rect.intersects(boundsOf(it), fieldBounds) }?.let { return it }
        root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.takeIf { it.isEditable }?.let { return it }
        return editables.maxByOrNull { boundsOf(it).bottom }
    }

    /** Who the open chat is with: the title at the top of the screen, or null when there's nothing clear. */
    fun chatTitle(): String? {
        val root = activeRoot() ?: return null
        val notTitle = Regex("^(?:back|navigate up|menu|more options|search|call|video call|voice call|online|typing…?|last seen.*|compose|new (?:message|chat|conversation|post|email)|messages?|chats?|reply|comments?|send|tap here.*|\\d+)$", RegexOption.IGNORE_CASE)
        val top = allNodes(root).mapNotNull { n ->
            val t = clean(n.text)
            val b = boundsOf(n)
            if (n.isEditable || t.isEmpty() || t.length > 60 || b.top > screenH * 0.16 || b.height() < 8 || notTitle.matches(t)) null
            else Triple(t, b, Regex("name|title|header|contact|recipient", RegexOption.IGNORE_CASE).containsMatchIn(n.viewIdResourceName?.substringAfterLast('/').orEmpty()))
        }
        return (top.filter { it.third }.maxByOrNull { it.second.height() } ?: top.maxByOrNull { it.second.height() })?.first
    }

    /** Is [title] still at the top of the screen? */
    fun titleShown(title: String): Boolean {
        val root = activeRoot() ?: return false
        return allNodes(root).any { !it.isEditable && boundsOf(it).top <= screenH * 0.16 && clean(it.text) == title }
    }

    /** The label/hint/id of the message box, to tell it from a search or address box. */
    fun messageFieldLabel(): String = messageField()?.let { listOf(ownText(it), it.viewIdResourceName.orEmpty()).joinToString(" ") }.orEmpty()

    /** Is element [n] the button that would send what's typed, even if it has no label? */
    fun isSendButton(n: Int): Boolean {
        val b = element(n)?.bounds ?: return false
        // chats have their box low on the screen; an icon beside a box further up is more likely a search button
        val low = messageField()?.let { boundsOf(it).centerY() > screenH * 0.4 } ?: false
        return sendCandidates().filter { low || it.score >= 80 }.any { it.bounds == b || (it.bounds.contains(b.centerX(), b.centerY()) && b.contains(it.bounds.centerX(), it.bounds.centerY())) }
    }

    /** Puts [text] in the message box again (it was gone when the user approved it). */
    fun fillMessageBox(text: String): Boolean {
        val f = messageField() ?: return false
        rememberField(f)
        val args = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text) }
        return runCatching { f.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args) }.getOrDefault(false)
    }

    /** What's in the message box now: "" when empty or only showing its hint, null when there's no box. */
    fun messageFieldText(): String? {
        val f = messageField() ?: return null
        runCatching { f.refresh() }
        if (f.isShowingHintText) return ""
        val t = clean(f.text)
        return if (t.isNotEmpty() && t == clean(f.hintText)) "" else t
    }

    /** How many non-editable things on screen show [snippet] (to see a sent message appear in the conversation). */
    fun countOnScreen(snippet: String): Int {
        val q = SendFlow.norm(snippet)
        if (q.isEmpty()) return 0
        val root = activeRoot() ?: return 0
        return allNodes(root, 2000).count {
            !it.isEditable && (SendFlow.norm(clean(it.text)).contains(q) || SendFlow.norm(clean(it.contentDescription)).contains(q))
        }
    }

    private fun idWords(n: AccessibilityNodeInfo, depth: Int = 0): String {
        val own = n.viewIdResourceName?.substringAfterLast('/')
            ?.replace(Regex("([a-z])([A-Z])"), "$1 $2")?.replace('_', ' ')?.lowercase().orEmpty()
        if (depth >= 2) return own
        val kids = (0 until minOf(n.childCount, 4)).mapNotNull { n.getChild(it) }.joinToString(" ") { idWords(it, depth + 1) }
        return "$own $kids".trim()
    }

    /** A button that might send: where it is, what it's called, why it was picked and how sure we are. */
    class SendTarget(val node: AccessibilityNodeInfo, val bounds: Rect, val label: String, val why: String, val score: Int)

    /**
     * Finds the Send button the way a person would: by its accessibility label ("Send", a paper-plane
     * described as send), by its name in the app, or by being the icon button right beside the text box.
     * Best first; microphone, emoji, attach, camera and similar buttons are never picked.
     */
    fun sendCandidates(): List<SendTarget> {
        val root = activeRoot() ?: return emptyList()
        val field = messageField()
        val fb = field?.let { boundsOf(it) } ?: Rect()
        val hasField = !fb.isEmpty
        val out = mutableListOf<SendTarget>()
        for (n in allNodes(root)) {
            if (!n.isClickable || n.isEditable || !n.isEnabled) continue
            val b = boundsOf(n)
            if (b.width() < 8 || b.height() < 8) continue
            if (hasField && b.contains(fb)) continue // the whole composer bar, not a button
            val words = listOf(ownText(n), childText(n)).filter { it.isNotEmpty() }.joinToString(" ").take(80)
            val ids = idWords(n)
            if (SendFlow.notSend.containsMatchIn("$words $ids")) continue
            val byLabel = SendFlow.sendWords.containsMatchIn(words)
            val byId = !byLabel && SendFlow.sendIds.containsMatchIn(ids)
            val beside = hasField && b.centerX() > fb.centerX() &&
                b.centerY() in (fb.top - fb.height() / 2)..(fb.bottom + fb.height() / 2)
            val icon = words.isEmpty() && b.width() < screenW / 4 && b.height() < screenH / 8
            var score = 0
            val why = mutableListOf<String>()
            if (byLabel) { score += 100; why += "its label “${words.take(30)}”" }
            if (byId) { score += 80; why += "its name in the app (${ids.take(30)})" }
            if (beside) { score += 40; why += "its place beside the text box" }
            else if (hasField && kotlin.math.abs(b.centerY() - fb.centerY()) > screenH / 4) score -= 40
            if (icon) { score += 10; if (!byLabel && !byId) why += "its icon" }
            if (score >= 50) out += SendTarget(n, b, words.ifEmpty { ids.ifEmpty { "icon" } }, why.joinToString(" and "), score)
        }
        return out.sortedWith(compareByDescending<SendTarget> { it.score }.thenByDescending { it.bounds.right })
    }

    /** An element from the latest read_screen as a send target (when the AI pointed at it). */
    fun target(n: Int): SendTarget? = element(n)?.let { e ->
        SendTarget(clickableAncestor(e.node) ?: e.node, e.bounds, e.label.ifEmpty { "element $n" }, "the button you picked", 1000)
    }

    suspend fun tapTarget(t: SendTarget): Boolean {
        val ok = runCatching { t.node.performAction(AccessibilityNodeInfo.ACTION_CLICK) }.getOrDefault(false)
        return ok || gesture(t.bounds.exactCenterX(), t.bounds.exactCenterY(), 60)
    }

    /** Full display size (screenshots are the whole display). */
    private fun displaySize(): android.graphics.Point = android.graphics.Point().also {
        @Suppress("DEPRECATION")
        getSystemService(android.hardware.display.DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY).getRealSize(it)
    }

    /** Taps a point given as fractions of a screenshot (from the vision model). */
    suspend fun tapDisplayFraction(x: Float, y: Float): Boolean {
        val p = displaySize()
        return gesture(x * p.x, y * p.y, 60)
    }

    fun displayPoint(x: Float, y: Float): Pair<Int, Int> = displaySize().let { (x * it.x).toInt() to (y * it.y).toInt() }

    /** The keyboard's Send/Enter key — only for single-line boxes, where Enter can't just add a new line. */
    fun pressEnterIfSingleLine(): Boolean {
        val f = messageField() ?: return false
        if (f.isMultiLine) return false
        return runCatching { f.performAction(AccessibilityAction.ACTION_IME_ENTER.id) }.getOrDefault(false)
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
