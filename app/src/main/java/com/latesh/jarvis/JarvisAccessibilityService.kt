package com.latesh.jarvis

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import java.util.Locale

class JarvisAccessibilityService : AccessibilityService() {

    data class UiElement(
        val text: String,
        val contentDescription: String,
        val viewId: String,
        val className: String,
        val clickable: Boolean,
        val editable: Boolean,
        val scrollable: Boolean,
        val bounds: Rect
    ) {
        fun label(): String {
            return when {
                text.isNotBlank() -> text
                contentDescription.isNotBlank() -> contentDescription
                viewId.isNotBlank() -> viewId.substringAfterLast('/')
                else -> ""
            }
        }
    }

    companion object {
        @Volatile
        var instance: JarvisAccessibilityService? = null
            private set

        @Volatile
        var lastScreenText: String = ""

        @Volatile
        var lastPackageName: String = ""

        private const val MAX_TREE_DEPTH = 16
        private const val MAX_TREE_NODES = 240
        private const val MAX_SCREEN_TEXT_LEN = 1800

        fun isReady(): Boolean = instance != null
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onUnbind(intent: Intent?): Boolean {
        if (instance === this) instance = null
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        super.onDestroy()
    }

    override fun onInterrupt() {}

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        event?.packageName?.toString()?.takeIf { it.isNotBlank() }?.let {
            lastPackageName = it
        }
        val elements = readUiTree()
        if (elements.isNotEmpty()) {
            val joined = elements
                .map { it.label().trim() }
                .filter { it.isNotEmpty() }
                .distinct()
                .joinToString(" | ")
            if (joined.isNotEmpty()) {
                lastScreenText = if (joined.length > MAX_SCREEN_TEXT_LEN) {
                    joined.substring(0, MAX_SCREEN_TEXT_LEN)
                } else {
                    joined
                }
            }
        }
    }

    private fun activeRoots(): List<AccessibilityNodeInfo> {
        val roots = mutableListOf<AccessibilityNodeInfo>()
        try {
            rootInActiveWindow?.let { roots.add(it) }
        } catch (_: Exception) {
        }
        try {
            for (win in windows) {
                val r = win.root ?: continue
                if (roots.none { it == r }) {
                    roots.add(r)
                }
            }
        } catch (_: Exception) {
        }
        return roots
    }

    fun readUiTree(): List<UiElement> {
        val root = try {
            rootInActiveWindow
        } catch (_: Exception) {
            null
        } ?: return emptyList()

        val result = mutableListOf<UiElement>()
        collectUiElements(root, result, 0)
        return result
    }

    private fun collectUiElements(
        node: AccessibilityNodeInfo?,
        out: MutableList<UiElement>,
        depth: Int
    ) {
        if (node == null || depth > MAX_TREE_DEPTH || out.size >= MAX_TREE_NODES) return

        val text = node.text?.toString()?.trim().orEmpty()
        val desc = node.contentDescription?.toString()?.trim().orEmpty()
        val viewId = node.viewIdResourceName?.trim().orEmpty()
        val cls = node.className?.toString()?.substringAfterLast('.').orEmpty()
        val bounds = Rect()
        node.getBoundsInScreen(bounds)

        if (text.isNotEmpty() || desc.isNotEmpty() || node.isEditable || node.isClickable) {
            if (bounds.width() > 0 && bounds.height() > 0) {
                out.add(
                    UiElement(
                        text = text,
                        contentDescription = desc,
                        viewId = viewId,
                        className = cls,
                        clickable = node.isClickable,
                        editable = node.isEditable || cls.contains("EditText", ignoreCase = true),
                        scrollable = node.isScrollable,
                        bounds = bounds
                    )
                )
            }
        }

        val count = node.childCount
        for (i in 0 until count) {
            if (out.size >= MAX_TREE_NODES) break
            collectUiElements(node.getChild(i), out, depth + 1)
        }
    }

    fun readUiTreeSummary(maxItems: Int = 25): String {
        val elements = readUiTree()
        if (elements.isEmpty()) return "Screen par readable UI elements nahi mile."
        return elements
            .filter { it.label().isNotBlank() || it.editable }
            .take(maxItems)
            .joinToString("\n") { el ->
                val tags = mutableListOf<String>()
                if (el.clickable) tags.add("btn")
                if (el.editable) tags.add("input")
                if (el.scrollable) tags.add("scroll")
                val tagStr = if (tags.isNotEmpty()) "[${tags.joinToString(",")}] " else ""
                val label = el.label().ifBlank { el.className.ifBlank { "element" } }
                "$tagStr$label"
            }
    }

    fun getCompactScreenContext(maxChars: Int = 320): String {
        val elements = readUiTree()
        val pkg = lastPackageName.ifBlank { "unknown" }
        val labels = elements
            .mapNotNull { el ->
                val lbl = el.label().trim().take(30)
                when {
                    lbl.isNotEmpty() && el.editable -> "input:$lbl"
                    lbl.isNotEmpty() && el.clickable -> "btn:$lbl"
                    lbl.isNotEmpty() -> lbl
                    el.editable -> "input:box"
                    else -> null
                }
            }
            .distinct()
            .take(16)
            .joinToString(", ")

        val raw = "Pkg:$pkg Screen: ${labels.ifBlank { lastScreenText.take(200) }}"
        return raw.take(maxChars)
    }

    fun clickByText(target: String): Boolean {
        val query = target.trim()
        if (query.isEmpty()) return false
        val qLower = query.lowercase(Locale.ROOT)

        for (root in activeRoots()) {
            // 1. Try exact match first
            val exactNode = findBestMatchingNode(root, qLower, exactOnly = true)
            if (exactNode != null && clickNodeOrGesture(exactNode)) return true

            // 2. Try partial/contains match
            val partialNode = findBestMatchingNode(root, qLower, exactOnly = false)
            if (partialNode != null && clickNodeOrGesture(partialNode)) return true
        }
        return false
    }

    fun clickByFuzzyText(target: String): Boolean {
        val cleaned = target
            .lowercase(Locale.ROOT)
            .replace(Regex("[^\\p{L}\\p{N}\\s]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        if (cleaned.isEmpty()) return false

        val tokens = cleaned.split(' ')
            .filter { it.length >= 3 }
            .sortedByDescending { it.length }

        for (token in tokens) {
            if (clickByText(token)) return true
        }
        return false
    }

    fun hasScrollableNode(): Boolean {
        val root = try {
            rootInActiveWindow
        } catch (_: Exception) {
            null
        } ?: return false
        return checkScrollable(root, 0)
    }

    private fun checkScrollable(node: AccessibilityNodeInfo?, depth: Int): Boolean {
        if (node == null || depth > MAX_TREE_DEPTH) return false
        if (node.isScrollable) return true
        for (i in 0 until node.childCount) {
            if (checkScrollable(node.getChild(i), depth + 1)) return true
        }
        return false
    }

    fun pressEnterOrSubmit(): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            for (root in activeRoots()) {
                val editables = mutableListOf<AccessibilityNodeInfo>()
                collectEditableNodes(root, editables, 0)
                val target = editables.firstOrNull { it.isFocused } ?: editables.firstOrNull()
                if (target != null && target.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)) {
                    return true
                }
            }
        }
        // Fallback: click common submit/search buttons
        val candidates = listOf("search", "send", "go", "submit", "done", "next")
        for (label in candidates) {
            if (clickByText(label)) return true
        }
        return false
    }

    fun detectSensitiveScreenReason(): String? {
        val pkg = lastPackageName.lowercase(Locale.ROOT)
        val bankingPkgs = listOf(
            "com.google.android.apps.nbu.paisa.user", // GPay
            "com.phonepe.app",
            "net.one97.paytm",
            "in.org.npci.upiapp", // BHIM
            "com.sbi", "com.hdfc", "com.icicibank", "com.axis.mobile", "com.kotak"
        )
        if (bankingPkgs.any { pkg.contains(it) }) {
            return "Banking/UPI app active ($lastPackageName)"
        }

        val screen = lastScreenText.lowercase(Locale.ROOT)
        val sensitiveKeywords = listOf(
            "enter upi pin", "upi pin", "enter otp", "one time password", "cvv",
            "enter password", "pay now", "confirm payment", "proceed to pay",
            "place order", "transfer money", "netbanking", "final submit", "debit card", "credit card"
        )
        val matched = sensitiveKeywords.firstOrNull { screen.contains(it) }
        return if (matched != null) "Sensitive screen keyword detected ('$matched')" else null
    }

    private fun findBestMatchingNode(
        root: AccessibilityNodeInfo,
        qLower: String,
        exactOnly: Boolean
    ): AccessibilityNodeInfo? {
        val matches = mutableListOf<AccessibilityNodeInfo>()
        collectMatchingNodes(root, qLower, exactOnly, matches, 0)
        if (matches.isEmpty()) return null
        // Prefer clickable nodes, then smaller (more specific) bounds
        return matches.sortedWith(
            compareByDescending<AccessibilityNodeInfo> { it.isClickable }
                .thenBy {
                    val r = Rect()
                    it.getBoundsInScreen(r)
                    r.width() * r.height()
                }
        ).firstOrNull()
    }

    private fun collectMatchingNodes(
        node: AccessibilityNodeInfo?,
        qLower: String,
        exactOnly: Boolean,
        out: MutableList<AccessibilityNodeInfo>,
        depth: Int
    ) {
        if (node == null || depth > MAX_TREE_DEPTH || out.size >= 40) return

        val text = node.text?.toString()?.trim()?.lowercase(Locale.ROOT).orEmpty()
        val desc = node.contentDescription?.toString()?.trim()?.lowercase(Locale.ROOT).orEmpty()
        val viewId = node.viewIdResourceName?.substringAfterLast('/')?.trim()?.lowercase(Locale.ROOT).orEmpty()

        val matched = if (exactOnly) {
            text == qLower || desc == qLower || viewId == qLower
        } else {
            (text.isNotEmpty() && text.contains(qLower)) ||
                (desc.isNotEmpty() && desc.contains(qLower)) ||
                (viewId.isNotEmpty() && viewId.contains(qLower))
        }

        if (matched) {
            val r = Rect()
            node.getBoundsInScreen(r)
            if (r.width() > 0 && r.height() > 0) {
                out.add(node)
            }
        }

        for (i in 0 until node.childCount) {
            collectMatchingNodes(node.getChild(i), qLower, exactOnly, out, depth + 1)
        }
    }

    private fun clickNodeOrGesture(node: AccessibilityNodeInfo): Boolean {
        var current: AccessibilityNodeInfo? = node
        var hops = 0
        while (current != null && hops < 6) {
            if (current.isClickable && current.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                return true
            }
            current = current.parent
            hops++
        }
        val rect = Rect()
        node.getBoundsInScreen(rect)
        if (rect.width() > 0 && rect.height() > 0) {
            return tapAt(rect.exactCenterX(), rect.exactCenterY())
        }
        return false
    }

    fun typeText(text: String, fieldHint: String? = null, submit: Boolean = false): Boolean {
        val hintLower = fieldHint?.trim()?.lowercase(Locale.ROOT).orEmpty()
        var targetNode: AccessibilityNodeInfo? = null

        for (root in activeRoots()) {
            val editables = mutableListOf<AccessibilityNodeInfo>()
            collectEditableNodes(root, editables, 0)
            if (editables.isEmpty()) continue

            if (hintLower.isNotEmpty()) {
                targetNode = editables.firstOrNull { node ->
                    val t = node.text?.toString()?.lowercase(Locale.ROOT).orEmpty()
                    val d = node.contentDescription?.toString()?.lowercase(Locale.ROOT).orEmpty()
                    val h = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        node.hintText?.toString()?.lowercase(Locale.ROOT).orEmpty()
                    } else {
                        ""
                    }
                    val id = node.viewIdResourceName?.lowercase(Locale.ROOT).orEmpty()
                    t.contains(hintLower) || d.contains(hintLower) || h.contains(hintLower) || id.contains(hintLower)
                }
            }
            if (targetNode == null) {
                targetNode = editables.firstOrNull { it.isFocused } ?: editables.firstOrNull()
            }
            if (targetNode != null) break
        }

        val node = targetNode ?: return false
        node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        node.performAction(AccessibilityNodeInfo.ACTION_CLICK)

        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        val ok = node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)

        if (ok && submit && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            node.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
        }
        return ok
    }

    private fun collectEditableNodes(
        node: AccessibilityNodeInfo?,
        out: MutableList<AccessibilityNodeInfo>,
        depth: Int
    ) {
        if (node == null || depth > MAX_TREE_DEPTH || out.size >= 40) return
        val cls = node.className?.toString().orEmpty()
        if (node.isEditable || cls.contains("EditText", ignoreCase = true)) {
            out.add(node)
        }
        for (i in 0 until node.childCount) {
            collectEditableNodes(node.getChild(i), out, depth + 1)
        }
    }

    fun scroll(direction: String): Boolean {
        val dir = normalizeDirection(direction)
        // Prefer real touch gesture for universal support across apps
        if (swipe(dir)) return true

        // Fallback to accessibility scroll action for vertical directions
        val root = rootInActiveWindow ?: return false
        val action = when (dir) {
            "down", "right" -> AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
            "up", "left" -> AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
            else -> return false
        }
        return findAndScrollNode(root, action, 0)
    }

    private fun findAndScrollNode(
        node: AccessibilityNodeInfo?,
        action: Int,
        depth: Int
    ): Boolean {
        if (node == null || depth > MAX_TREE_DEPTH) return false
        if (node.isScrollable && node.performAction(action)) return true
        for (i in 0 until node.childCount) {
            if (findAndScrollNode(node.getChild(i), action, depth + 1)) return true
        }
        return false
    }

    fun swipe(direction: String, durationMs: Long = 320L): Boolean {
        val dir = normalizeDirection(direction)
        val dm = resources.displayMetrics
        val w = dm.widthPixels.toFloat()
        val h = dm.heightPixels.toFloat()
        if (w <= 0f || h <= 0f) return false

        val startX: Float
        val startY: Float
        val endX: Float
        val endY: Float

        when (dir) {
            "down" -> {
                // Scroll down to see content below -> drag finger upward
                startX = w * 0.5f
                startY = h * 0.76f
                endX = w * 0.5f
                endY = h * 0.24f
            }
            "up" -> {
                // Scroll up to see content above -> drag finger downward
                startX = w * 0.5f
                startY = h * 0.26f
                endX = w * 0.5f
                endY = h * 0.76f
            }
            "left" -> {
                // Swipe finger right-to-left
                startX = w * 0.82f
                startY = h * 0.5f
                endX = w * 0.18f
                endY = h * 0.5f
            }
            "right" -> {
                // Swipe finger left-to-right
                startX = w * 0.18f
                startY = h * 0.5f
                endX = w * 0.82f
                endY = h * 0.5f
            }
            else -> return false
        }

        val path = Path().apply {
            moveTo(startX, startY)
            lineTo(endX, endY)
        }
        val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        return try {
            dispatchGesture(gesture, null, null)
        } catch (_: Exception) {
            false
        }
    }

    fun tapAt(x: Float, y: Float): Boolean {
        if (x < 0f || y < 0f) return false
        val path = Path().apply {
            moveTo(x, y)
            lineTo(x + 1f, y + 1f)
        }
        val stroke = GestureDescription.StrokeDescription(path, 0L, 60L)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        return try {
            dispatchGesture(gesture, null, null)
        } catch (_: Exception) {
            false
        }
    }

    private fun normalizeDirection(raw: String): String {
        val d = raw.trim().lowercase(Locale.ROOT)
        return when {
            d in setOf("up", "upar", "top", "scroll_up", "swipe_up") -> "up"
            d in setOf("down", "neeche", "niche", "bottom", "scroll_down", "swipe_down") -> "down"
            d in setOf("left", "baye", "baaye", "swipe_left") -> "left"
            d in setOf("right", "daye", "daaye", "swipe_right") -> "right"
            else -> d
        }
    }

    fun performGlobalActionByName(name: String): Boolean {
        val normalized = name.trim().lowercase(Locale.ROOT)
            .replace('-', '_')
            .replace(' ', '_')

        val actionCode = when (normalized) {
            "home", "ghar" -> GLOBAL_ACTION_HOME
            "back", "peeche", "piche", "wapas" -> GLOBAL_ACTION_BACK
            "recents", "recent", "recent_apps", "overview" -> GLOBAL_ACTION_RECENTS
            "notifications", "notification", "notif" -> GLOBAL_ACTION_NOTIFICATIONS
            "quick_settings", "quicksettings", "control_center", "panel" -> GLOBAL_ACTION_QUICK_SETTINGS
            "lock_screen", "lock", "lockscreen", "screen_lock" -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) GLOBAL_ACTION_LOCK_SCREEN
                else return false
            }
            "screenshot", "screen_shot", "take_screenshot" -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) GLOBAL_ACTION_TAKE_SCREENSHOT
                else return false
            }
            "power_dialog", "power", "power_menu" -> GLOBAL_ACTION_POWER_DIALOG
            else -> return false
        }
        return try {
            performGlobalAction(actionCode)
        } catch (_: Exception) {
            false
        }
    }
}
