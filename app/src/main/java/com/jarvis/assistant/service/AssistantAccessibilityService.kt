package com.jarvis.assistant.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

class AssistantAccessibilityService : AccessibilityService() {

    data class UiElement(
        val index: Int,
        val className: String,
        val text: String,
        val contentDesc: String,
        val viewId: String,
        val clickable: Boolean,
        val editable: Boolean,
        val scrollable: Boolean,
        val centerX: Int,
        val centerY: Int,
        val node: AccessibilityNodeInfo
    ) {
        fun label(): String = text.ifBlank { contentDesc }.ifBlank { viewId.substringAfterLast("/") }
    }

    companion object {
        @Volatile
        var instance: AssistantAccessibilityService? = null
            private set

        @Volatile
        var currentPackageName: String = ""
            private set

        fun isRunning(): Boolean = instance != null
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        event?.packageName?.toString()?.let { pkg ->
            if (pkg.isNotBlank() && pkg != packageName) {
                currentPackageName = pkg
            }
        }
    }

    override fun onInterrupt() {}

    override fun onDestroy() {
        super.onDestroy()
        instance = null
    }

    fun goHome(): Boolean = performGlobalAction(GLOBAL_ACTION_HOME)
    fun goBack(): Boolean = performGlobalAction(GLOBAL_ACTION_BACK)
    fun openRecents(): Boolean = performGlobalAction(GLOBAL_ACTION_RECENTS)
    fun openNotifications(): Boolean = performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS)
    fun openQuickSettings(): Boolean = performGlobalAction(GLOBAL_ACTION_QUICK_SETTINGS)

    fun lockScreen(): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN) else false

    fun takeScreenshot(): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) performGlobalAction(GLOBAL_ACTION_TAKE_SCREENSHOT) else false

    fun openPowerDialog(): Boolean = performGlobalAction(GLOBAL_ACTION_POWER_DIALOG)

    fun dumpInteractiveElements(maxItems: Int = 45): List<UiElement> {
        val result = mutableListOf<UiElement>()
        val roots = mutableListOf<AccessibilityNodeInfo>()
        try {
            windows?.forEach { w ->
                val r = w.root
                if (r != null && r.packageName?.toString() != packageName) {
                    roots.add(r)
                }
            }
        } catch (_: Exception) {}
        if (roots.isEmpty()) {
            rootInActiveWindow?.let { roots.add(it) }
        }
        for (root in roots) {
            collectNodes(root, result, maxItems)
            if (result.size >= maxItems) break
        }
        return result
    }

    fun formatUiTreeForLlm(maxItems: Int = 40): String {
        val elements = dumpInteractiveElements(maxItems)
        if (elements.isEmpty()) return "Screen: empty or secure window ($currentPackageName)"
        return buildString {
            appendLine("Active app package: $currentPackageName")
            elements.forEach { el ->
                val flags = buildList {
                    if (el.clickable) add("tap")
                    if (el.editable) add("input")
                    if (el.scrollable) add("scroll")
                }.joinToString(",")
                appendLine("[${el.index}] (${el.className}) \"${el.label().take(55)}\" [$flags] @(${el.centerX},${el.centerY})")
            }
        }
    }

    private fun collectNodes(
        node: AccessibilityNodeInfo,
        out: MutableList<UiElement>,
        maxItems: Int
    ) {
        if (out.size >= maxItems) return
        val rect = Rect()
        node.getBoundsInScreen(rect)
        val text = node.text?.toString()?.trim().orEmpty()
        val desc = node.contentDescription?.toString()?.trim().orEmpty()
        val viewId = node.viewIdResourceName.orEmpty()
        val visible = node.isVisibleToUser && rect.width() > 4 && rect.height() > 4
        val useful = visible && (
            node.isClickable || node.isEditable || node.isScrollable ||
            text.isNotEmpty() || desc.isNotEmpty()
        )
        if (useful) {
            val simpleClass = node.className?.toString()?.substringAfterLast(".") ?: "View"
            out.add(
                UiElement(
                    index = out.size,
                    className = simpleClass,
                    text = text,
                    contentDesc = desc,
                    viewId = viewId,
                    clickable = node.isClickable,
                    editable = node.isEditable,
                    scrollable = node.isScrollable,
                    centerX = rect.centerX(),
                    centerY = rect.centerY(),
                    node = node
                )
            )
        }
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            collectNodes(child, out, maxItems)
            if (out.size >= maxItems) return
        }
    }

    fun tapAt(x: Float, y: Float): Boolean {
        val path = Path().apply { moveTo(x, y) }
        val stroke = GestureDescription.StrokeDescription(path, 0L, 65L)
        return dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), null, null)
    }

    fun doubleTapCenter(): Boolean {
        val dm = resources.displayMetrics
        val cx = dm.widthPixels / 2f
        val cy = dm.heightPixels / 2f
        val p1 = Path().apply { moveTo(cx, cy) }
        val p2 = Path().apply { moveTo(cx, cy) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(p1, 0L, 45L))
            .addStroke(GestureDescription.StrokeDescription(p2, 110L, 45L))
            .build()
        return dispatchGesture(gesture, null, null)
    }

    fun tapByIndex(index: Int): Boolean {
        val el = dumpInteractiveElements(50).getOrNull(index) ?: return false
        return clickElement(el)
    }

    fun clickByText(targetText: String): Boolean {
        val elements = dumpInteractiveElements(55)
        val exact = elements.firstOrNull {
            it.text.equals(targetText, true) || it.contentDesc.equals(targetText, true)
        }
        val partial = elements.firstOrNull {
            it.text.contains(targetText, true) ||
            it.contentDesc.contains(targetText, true) ||
            it.viewId.contains(targetText, true)
        }
        val chosen = exact ?: partial
        if (chosen != null) return clickElement(chosen)

        val root = rootInActiveWindow ?: return false
        val nodes = root.findAccessibilityNodeInfosByText(targetText)
        for (node in nodes) {
            if (clickNodeOrParent(node)) return true
        }
        return false
    }

    private fun clickElement(el: UiElement): Boolean {
        if (clickNodeOrParent(el.node)) return true
        return tapAt(el.centerX.toFloat(), el.centerY.toFloat())
    }

    private fun clickNodeOrParent(node: AccessibilityNodeInfo): Boolean {
        var current: AccessibilityNodeInfo? = node
        while (current != null) {
            if (current.isClickable) {
                if (current.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
            }
            current = current.parent
        }
        val rect = Rect()
        node.getBoundsInScreen(rect)
        return if (rect.width() > 4 && rect.height() > 4) {
            tapAt(rect.centerX().toFloat(), rect.centerY().toFloat())
        } else false
    }

    fun typeTextInFocusedOrIndex(text: String, targetIndex: Int? = null, submitIme: Boolean = false): Boolean {
        val elements = dumpInteractiveElements(55)
        val targetNode = if (targetIndex != null) {
            elements.getOrNull(targetIndex)?.node
        } else {
            rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
                ?: elements.firstOrNull { it.editable }?.node
        } ?: return false

        targetNode.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        clickNodeOrParent(targetNode)
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        val typed = targetNode.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        if (typed && submitIme && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            targetNode.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
        }
        return typed
    }

    fun scrollScreen(forward: Boolean): Boolean {
        val metrics = resources.displayMetrics
        val cx = metrics.widthPixels / 2f
        val startY = if (forward) metrics.heightPixels * 0.76f else metrics.heightPixels * 0.25f
        val endY = if (forward) metrics.heightPixels * 0.22f else metrics.heightPixels * 0.76f
        val path = Path().apply {
            moveTo(cx, startY)
            lineTo(cx, endY)
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0L, 300L))
            .build()
        return dispatchGesture(gesture, null, null)
    }

    fun swipeHorizontal(leftToRight: Boolean): Boolean {
        val metrics = resources.displayMetrics
        val cy = metrics.heightPixels / 2f
        val startX = if (leftToRight) metrics.widthPixels * 0.15f else metrics.widthPixels * 0.85f
        val endX = if (leftToRight) metrics.widthPixels * 0.85f else metrics.widthPixels * 0.15f
        val path = Path().apply {
            moveTo(startX, cy)
            lineTo(endX, cy)
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0L, 260L))
            .build()
        return dispatchGesture(gesture, null, null)
    }

    fun isSecureUpiPinScreen(): Boolean {
        val elements = dumpInteractiveElements(40)
        val joined = elements.joinToString(" ") { "${it.text} ${it.contentDesc}" }.lowercase()
        return joined.contains("enter upi pin") ||
            joined.contains("upi pin") ||
            joined.contains("enter pin") ||
            joined.contains("mpin") ||
            currentPackageName.contains("npci")
    }

    fun isCaptchaScreen(): Boolean {
        val elements = dumpInteractiveElements(45)
        val joined = elements.joinToString(" ") { "${it.text} ${it.contentDesc} ${it.viewId}" }.lowercase()
        return joined.contains("captcha") ||
            joined.contains("verify you are human") ||
            joined.contains("recaptcha") ||
            joined.contains("i'm not a robot")
    }

    fun pasteTextIntoFocusedOrIndex(text: String, targetIndex: Int? = null, submitIme: Boolean = false): Boolean {
        val cm = getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
        cm.setPrimaryClip(android.content.ClipData.newPlainText("jarvis_input", text))

        val elements = dumpInteractiveElements(55)
        val targetNode = if (targetIndex != null) {
            elements.getOrNull(targetIndex)?.node
        } else {
            rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
                ?: elements.firstOrNull { it.editable }?.node
        } ?: return false

        targetNode.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        clickNodeOrParent(targetNode)
        val ok = targetNode.performAction(AccessibilityNodeInfo.ACTION_PASTE) ||
            typeTextInFocusedOrIndex(text, targetIndex, submitIme)
        if (ok && submitIme && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            targetNode.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
        }
        return ok
    }

    suspend fun captureScreenJpegBase64(): String? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        if (isSecureUpiPinScreen()) return null
        return kotlinx.coroutines.suspendCancellableCoroutine { cont ->
            try {
                takeScreenshot(
                    android.view.Display.DEFAULT_DISPLAY,
                    mainExecutor,
                    object : TakeScreenshotCallback {
                        override fun onSuccess(screenshot: ScreenshotResult) {
                            val bmp = runCatching {
                                android.graphics.Bitmap.wrapHardwareBuffer(
                                    screenshot.hardwareBuffer,
                                    screenshot.colorSpace
                                )?.copy(android.graphics.Bitmap.Config.ARGB_8888, false)
                            }.getOrNull()
                            runCatching { screenshot.hardwareBuffer.close() }
                            if (bmp == null) {
                                if (cont.isActive) cont.resumeWith(Result.success(null))
                                return
                            }
                            val maxW = 720f
                            val scale = (maxW / bmp.width).coerceAtMost(1f)
                            val scaled = if (scale < 1f) {
                                android.graphics.Bitmap.createScaledBitmap(
                                    bmp,
                                    (bmp.width * scale).toInt(),
                                    (bmp.height * scale).toInt(),
                                    true
                                )
                            } else bmp
                            val out = java.io.ByteArrayOutputStream()
                            scaled.compress(android.graphics.Bitmap.CompressFormat.JPEG, 65, out)
                            if (scaled !== bmp) scaled.recycle()
                            bmp.recycle()
                            val b64 = android.util.Base64.encodeToString(out.toByteArray(), android.util.Base64.NO_WRAP)
                            if (cont.isActive) cont.resumeWith(Result.success(b64))
                        }

                        override fun onFailure(errorCode: Int) {
                            if (cont.isActive) cont.resumeWith(Result.success(null))
                        }
                    }
                )
            } catch (_: Exception) {
                if (cont.isActive) cont.resumeWith(Result.success(null))
            }
        }
    }

    fun readScreenSummary(): String {
        val items = dumpInteractiveElements(25)
            .map { it.label() }
            .filter { it.length > 1 }
            .distinct()
        return if (items.isEmpty()) "No readable text found on screen right now."
        else items.take(12).joinToString(". ")
    }

    suspend fun readFullPageContent(): String {
        val collected = linkedSetOf<String>()
        repeat(3) { page ->
            dumpInteractiveElements(55)
                .map { it.label() }
                .filter { it.length > 18 }
                .forEach { collected.add(it) }
            if (page < 2) {
                scrollScreen(true)
                kotlinx.coroutines.delay(550)
            }
        }
        return if (collected.isEmpty()) readScreenSummary()
        else collected.take(14).joinToString(". ")
    }

    suspend fun toggleQuickSettingTile(vararg tileNames: String): Boolean {
        if (!openQuickSettings()) return false
        kotlinx.coroutines.delay(700)
        var hit = tileNames.any { clickByText(it) }
        if (!hit) {
            swipeHorizontal(leftToRight = false)
            kotlinx.coroutines.delay(500)
            hit = tileNames.any { clickByText(it) }
        }
        kotlinx.coroutines.delay(350)
        goBack()
        return hit
    }
}
