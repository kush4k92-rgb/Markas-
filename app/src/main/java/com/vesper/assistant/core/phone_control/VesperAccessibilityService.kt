package com.vesper.assistant.core.phone_control

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.view.Display
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.resume

data class IndexedUiNode(
    val index: Int,
    val role: String,
    val text: String,
    val desc: String,
    val shortId: String,
    val clickable: Boolean,
    val editable: Boolean,
    val scrollable: Boolean,
    val checkable: Boolean,
    val checked: Boolean,
    val normX: Int,
    val normY: Int,
    val bounds: Rect,
    val nodeRef: AccessibilityNodeInfo
)

data class ScreenPerception(
    val packageName: String,
    val indexedNodes: List<IndexedUiNode>,
    val compactText: String,
    val jsonSnapshot: String,
    val isSparseOrWebView: Boolean,
    val isKeyboardVisible: Boolean,
    val keyboardTopNormY: Int,
    val hasWebViewOrCanvas: Boolean = false
)

sealed interface ScreenCaptureResult {
    data class Success(val base64Jpeg: String) : ScreenCaptureResult
    data object SecureScreenBlocked : ScreenCaptureResult
    data object Throttled : ScreenCaptureResult
    data class Unavailable(val reason: String) : ScreenCaptureResult
}

/**
 * Hardened Accessibility Service for VESPER:
 * - Anti-self-interference window filter ignoring VESPER's own overlay & soft keyboard.
 * - Keyboard visibility & top-Y tracking so gestures never mis-tap soft keyboard keys.
 * - Event-driven UI settle waiting (`TYPE_WINDOW_STATE_CHANGED` / `TYPE_WINDOW_CONTENT_CHANGED`).
 * - Viewport-only indexed node tree with normalized 0..1000 coordinates via WindowMetrics.
 * - Full human gesture suite + 3-tier text input (setText -> clipboard paste w/ restore -> IME enter).
 * - Rate-limited Android 11+ screenshot vision fallback (1150ms cooldown) with FLAG_SECURE detection.
 */
class VesperAccessibilityService : AccessibilityService() {

    enum class ScrollDirection { UP, DOWN, LEFT, RIGHT }

    enum class GlobalKey {
        BACK, HOME, RECENTS, NOTIFICATIONS, QUICK_SETTINGS, LOCK_SCREEN, TAKE_SCREENSHOT
    }

    private val lastWindowStateChangeMs = AtomicLong(0L)
    private val lastContentChangeMs = AtomicLong(0L)
    private val lastScreenshotMs = AtomicLong(0L)
    private val gestureMutex = Mutex()
    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile
    private var lastIndexedNodes: List<IndexedUiNode> = emptyList()

    @Volatile
    private var keyboardTopY: Int = Int.MAX_VALUE

    override fun onServiceConnected() {
        super.onServiceConnected()
        _isConnected.value = true
        instance = this
        refreshKeyboardState()
        val initialPkg = try { rootInActiveWindow?.packageName?.toString() } catch (_: Exception) { null }
        if (!initialPkg.isNullOrBlank() && initialPkg != packageName) {
            _currentPackageName.value = initialPkg
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        val now = System.currentTimeMillis()
        val pkg = event.packageName?.toString()
        if (!pkg.isNullOrBlank() && pkg != packageName) {
            _currentPackageName.value = pkg
        }
        when (event.eventType) {
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> {
                lastWindowStateChangeMs.set(now)
                lastContentChangeMs.set(now)
                refreshKeyboardState()
            }
            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED,
            AccessibilityEvent.TYPE_VIEW_SCROLLED -> {
                lastContentChangeMs.set(now)
            }
            AccessibilityEvent.TYPE_WINDOWS_CHANGED -> {
                refreshKeyboardState()
            }
        }
    }

    override fun onInterrupt() {
        // No continuous background speech/actions to interrupt here.
    }

    override fun onUnbind(intent: Intent?): Boolean {
        _isConnected.value = false
        _isKeyboardVisible.value = false
        lastIndexedNodes = emptyList()
        if (instance === this) instance = null
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        _isConnected.value = false
        _isKeyboardVisible.value = false
        lastIndexedNodes = emptyList()
        if (instance === this) instance = null
        super.onDestroy()
    }

    /**
     * Launches an Activity Intent from the privileged AccessibilityService context so Android 10+
     * background activity launch (BAL) restrictions do not block app switching.
     */
    fun launchIntentFromService(intent: Intent): Boolean {
        return try {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
            startActivity(intent)
            true
        } catch (_: Exception) {
            false
        }
    }

    fun getScreenBounds(): Rect {
        val wm = getSystemService(Context.WINDOW_SERVICE) as? WindowManager
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && wm != null) {
            val b = wm.currentWindowMetrics.bounds
            if (b.width() > 0 && b.height() > 0) b else Rect(0, 0, resources.displayMetrics.widthPixels, resources.displayMetrics.heightPixels)
        } else {
            val dm = resources.displayMetrics
            Rect(0, 0, dm.widthPixels.coerceAtLeast(1), dm.heightPixels.coerceAtLeast(1))
        }
    }

    private fun refreshKeyboardState() {
        val windowList = try { windows } catch (_: Exception) { emptyList() }
        val imeWindow = windowList.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }
        if (imeWindow != null) {
            val rect = Rect()
            imeWindow.getBoundsInScreen(rect)
            val screenH = getScreenBounds().height()
            val visible = rect.height() > (screenH * 0.12f) && rect.top < screenH
            _isKeyboardVisible.value = visible
            keyboardTopY = if (visible) rect.top else Int.MAX_VALUE
        } else {
            _isKeyboardVisible.value = false
            keyboardTopY = Int.MAX_VALUE
        }
    }

    /**
     * Selects the topmost TYPE_APPLICATION window whose packageName != VESPER's own packageName,
     * ignoring overlays, status/nav bars, and the soft keyboard.
     */
    fun resolveTargetAppRoot(): AccessibilityNodeInfo? {
        val windowList = try { windows } catch (_: Exception) { emptyList() }
        val screenBounds = getScreenBounds()
        val appCandidates = windowList
            .filter { win ->
                if (win.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD) return@filter false
                win.type == AccessibilityWindowInfo.TYPE_APPLICATION ||
                    win.type == AccessibilityWindowInfo.TYPE_SYSTEM
            }
            .sortedByDescending { it.layer }

        for (win in appCandidates) {
            val root = try { win.root } catch (_: Exception) { null } ?: continue
            val pkg = root.packageName?.toString().orEmpty()
            if (!shouldAcceptWindowPackage(pkg, packageName)) continue
            if (win.type == AccessibilityWindowInfo.TYPE_SYSTEM && !WindowNodeExtractor.isAllowedSystemDialog(pkg)) {
                continue
            }
            val winBounds = Rect()
            try { win.getBoundsInScreen(winBounds) } catch (_: Exception) {}
            if (WindowNodeExtractor.isWindowTooSmallPiP(winBounds.width(), screenBounds.width(), pkg)) {
                continue
            }
            return root
        }

        val fallback = try { rootInActiveWindow } catch (_: Exception) { null }
        val fallbackPkg = fallback?.packageName?.toString().orEmpty()
        return if (fallback != null && shouldAcceptWindowPackage(fallbackPkg, packageName)) {
            fallback
        } else {
            null
        }
    }

    /**
     * Waits dynamically until the target app enters foreground and UI content stops churning.
     */
    suspend fun waitForUiSettle(
        targetPackage: String? = null,
        minWaitMs: Long = 350L,
        maxWaitMs: Long = 3500L
    ) {
        val startMs = System.currentTimeMillis()
        delay(minWaitMs.coerceAtLeast(350L))
        val target = targetPackage?.trim()?.lowercase().orEmpty()

        while (System.currentTimeMillis() - startMs < maxWaitMs) {
            val root = resolveTargetAppRoot() ?: rootInActiveWindow
            val currentPkg = (root?.packageName?.toString() ?: _currentPackageName.value).lowercase()
            val pkgMatches = target.isEmpty() || currentPkg.contains(target)
            val quietForMs = System.currentTimeMillis() - maxOf(lastWindowStateChangeMs.get(), lastContentChangeMs.get())
            val stillLoading = root?.let { isTreeLikelyLoading(it) } ?: false
            if (pkgMatches && quietForMs >= 300L && !stillLoading) {
                return
            }
            delay(250L)
        }
    }

    private fun isTreeLikelyLoading(root: AccessibilityNodeInfo): Boolean {
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var visited = 0
        var interactiveCount = 0
        while (queue.isNotEmpty() && visited < 60) {
            val node = queue.removeFirst()
            visited++
            val cls = node.className?.toString().orEmpty().lowercase()
            if (cls.contains("progressbar")) return true
            val txt = node.text?.toString().orEmpty().lowercase()
            if (txt == "loading..." || txt == "loading" || txt == "please wait...") return true
            if (node.isClickable || node.isEditable) interactiveCount++
            for (i in 0 until node.childCount) {
                node.getChild(i)?.let { queue.add(it) }
            }
        }
        return interactiveCount < 3
    }

    /**
     * Extracts a pruned, viewport-only indexed node list of the topmost target app window.
     */
    fun perceiveScreen(maxNodes: Int = MAX_TREE_NODES): ScreenPerception {
        refreshKeyboardState()
        val screenBounds = getScreenBounds()
        val screenW = screenBounds.width().coerceAtLeast(1)
        val screenH = screenBounds.height().coerceAtLeast(1)
        val root = resolveTargetAppRoot()
            ?: return ScreenPerception(
                packageName = _currentPackageName.value,
                indexedNodes = emptyList(),
                compactText = "(no accessible app window)",
                jsonSnapshot = JSONObject()
                    .put("package", _currentPackageName.value)
                    .put("nodeCount", 0)
                    .put("nodes", JSONArray())
                    .toString(),
                isSparseOrWebView = true,
                isKeyboardVisible = _isKeyboardVisible.value,
                keyboardTopNormY = pxToNorm(0, keyboardTopY.coerceAtMost(screenH), screenW, screenH).second
            )

        val pkg = root.packageName?.toString().orEmpty().ifBlank { _currentPackageName.value }
        if (com.vesper.assistant.core.privacy.PrivacyShieldRepository.getInstance(this).isProtected(pkg)) {
            return ScreenPerception(
                packageName = pkg,
                indexedNodes = emptyList(),
                compactText = com.vesper.assistant.core.privacy.PrivacyShieldRepository.BLOCKED_MESSAGE,
                jsonSnapshot = JSONObject()
                    .put("package", pkg)
                    .put("privacyShieldBlocked", true)
                    .put("nodeCount", 0)
                    .put("nodes", JSONArray())
                    .toString(),
                isSparseOrWebView = false,
                isKeyboardVisible = _isKeyboardVisible.value,
                keyboardTopNormY = pxToNorm(0, keyboardTopY.coerceAtMost(screenH), screenW, screenH).second
            )
        }
        val nodes = mutableListOf<IndexedUiNode>()
        val nodesJson = JSONArray()
        val compactBuilder = StringBuilder()
        var sawWebView = false
        var clickableCount = 0
        var unlabeledClickableCount = 0

        val queue = ArrayDeque<Pair<AccessibilityNodeInfo, Int>>()
        queue.add(root to 0)
        var visited = 0

        while (queue.isNotEmpty() && nodes.size < maxNodes && visited < MAX_VISIT_NODES) {
            val (node, depth) = queue.removeFirst()
            visited++
            if (depth > WindowNodeExtractor.MAX_TREE_DEPTH) continue

            val className = node.className?.toString().orEmpty()
            if (WindowNodeExtractor.isWebViewOrCanvasClass(className)) {
                sawWebView = true
            }

            if (node.isVisibleToUser) {
                val rect = Rect()
                node.getBoundsInScreen(rect)
                val onScreen = rect.width() > 6 && rect.height() > 6 &&
                    rect.right > screenBounds.left && rect.left < screenBounds.right &&
                    rect.bottom > screenBounds.top && rect.top < screenBounds.bottom

                val rawText = node.text?.toString()?.trim().orEmpty()
                val rawDesc = node.contentDescription?.toString()?.trim().orEmpty()
                val clickable = node.isClickable
                val bubbledText = if (clickable && rawText.isEmpty() && rawDesc.isEmpty()) {
                    bubbleChildLabels(node)
                } else {
                    ""
                }
                val text = rawText.ifEmpty { bubbledText }
                val desc = rawDesc
                val shortId = node.viewIdResourceName?.substringAfterLast("/")?.trim().orEmpty()
                val editable = node.isEditable
                val scrollable = node.isScrollable
                val checkable = node.isCheckable

                // Drop redundant empty wrapper layouts (containers with no label/action)
                val isMeaningful = WindowNodeExtractor.isMeaningfulNode(
                    clickable = clickable,
                    editable = editable,
                    scrollable = scrollable,
                    checkable = checkable,
                    text = text,
                    desc = desc
                )
                if (onScreen && isMeaningful) {
                    val idx = nodes.size
                    val role = className.substringAfterLast(".").ifBlank { "View" }
                    val (normX, normY) = pxToNorm(rect.centerX(), rect.centerY(), screenW, screenH)

                    if (clickable) {
                        clickableCount++
                        if (text.isEmpty() && desc.isEmpty()) unlabeledClickableCount++
                    }

                    val indexed = IndexedUiNode(
                        index = idx,
                        role = role,
                        text = text.take(80),
                        desc = desc.take(60),
                        shortId = shortId.take(40),
                        clickable = clickable,
                        editable = editable,
                        scrollable = scrollable,
                        checkable = checkable,
                        checked = node.isChecked,
                        normX = normX,
                        normY = normY,
                        bounds = rect,
                        nodeRef = node
                    )
                    nodes += indexed

                    val flags = buildList {
                        if (clickable) add("click")
                        if (editable) add("edit")
                        if (scrollable) add("scroll")
                        if (checkable) add(if (node.isChecked) "check:on" else "check:off")
                    }.joinToString("/")

                    compactBuilder.append(
                        WindowNodeExtractor.formatCompactNodeLine(
                            index = idx,
                            role = role,
                            text = text,
                            desc = desc,
                            shortId = shortId,
                            flags = flags,
                            normX = normX,
                            normY = normY
                        )
                    ).append('\n')

                    val obj = JSONObject()
                        .put("idx", idx)
                        .put("cls", role)
                        .put("x", normX)
                        .put("y", normY)
                    if (text.isNotEmpty()) obj.put("text", text.take(80))
                    if (desc.isNotEmpty() && desc != text) obj.put("desc", desc.take(60))
                    if (shortId.isNotEmpty()) obj.put("id", shortId.take(40))
                    if (clickable) obj.put("click", true)
                    if (editable) obj.put("edit", true)
                    if (scrollable) obj.put("scroll", true)
                    if (checkable) obj.put("check", true)
                    nodesJson.put(obj)
                }
            }

            if (depth < WindowNodeExtractor.MAX_TREE_DEPTH) {
                for (i in 0 until node.childCount) {
                    node.getChild(i)?.let { queue.add(it to (depth + 1)) }
                }
            }
        }

        lastIndexedNodes = nodes
        val isSparse = nodes.size < 5 || sawWebView ||
            (clickableCount > 0 && unlabeledClickableCount * 4 >= clickableCount * 3)
        val kbNormY = if (_isKeyboardVisible.value) {
            pxToNorm(0, keyboardTopY.coerceAtMost(screenH), screenW, screenH).second
        } else 1000

        return ScreenPerception(
            packageName = pkg,
            indexedNodes = nodes,
            compactText = compactBuilder.toString().trim(),
            jsonSnapshot = JSONObject()
                .put("package", pkg)
                .put("nodeCount", nodesJson.length())
                .put("keyboardVisible", _isKeyboardVisible.value)
                .put("nodes", nodesJson)
                .toString(),
            isSparseOrWebView = isSparse,
            isKeyboardVisible = _isKeyboardVisible.value,
            keyboardTopNormY = kbNormY,
            hasWebViewOrCanvas = sawWebView
        )
    }

    fun dumpScreenTree(maxNodes: Int = MAX_TREE_NODES): String = perceiveScreen(maxNodes).jsonSnapshot

    /**
     * Rate-limited Android 11+ screenshot capture enforcing a strict 1150ms minimum cooldown
     * and returning [ScreenCaptureResult.SecureScreenBlocked] on FLAG_SECURE windows.
     */
    suspend fun captureScreenResult(maxWidth: Int = 720, quality: Int = 65): ScreenCaptureResult {
        if (com.vesper.assistant.core.privacy.PrivacyShieldRepository.getInstance(this).isProtected(_currentPackageName.value)) {
            return ScreenCaptureResult.SecureScreenBlocked
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            return ScreenCaptureResult.Unavailable("Screenshot API requires Android 11+.")
        }
        val now = System.currentTimeMillis()
        if (shouldThrottleScreenshot(now, lastScreenshotMs.get(), SCREENSHOT_COOLDOWN_MS)) {
            return ScreenCaptureResult.Throttled
        }
        lastScreenshotMs.set(now)

        return suspendCancellableCoroutine { cont ->
            try {
                takeScreenshot(
                    Display.DEFAULT_DISPLAY,
                    mainExecutor,
                    object : TakeScreenshotCallback {
                        override fun onSuccess(screenshot: ScreenshotResult) {
                            val encoded = encodeScreenshotResult(screenshot, maxWidth, quality)
                            if (cont.isActive) {
                                if (encoded != null) cont.resume(ScreenCaptureResult.Success(encoded))
                                else cont.resume(ScreenCaptureResult.Unavailable("Failed to encode screenshot."))
                            }
                        }

                        override fun onFailure(errorCode: Int) {
                            if (!cont.isActive) return
                            // ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT = 3
                            // ERROR_TAKE_SCREENSHOT_SECURE_WINDOW = 6 (API 34+)
                            val result = when (errorCode) {
                                3 -> ScreenCaptureResult.Throttled
                                6 -> ScreenCaptureResult.SecureScreenBlocked
                                ERROR_TAKE_SCREENSHOT_INTERNAL_ERROR -> ScreenCaptureResult.Unavailable("Internal screenshot error.")
                                else -> ScreenCaptureResult.Unavailable("Screenshot failed (code $errorCode).")
                            }
                            cont.resume(result)
                        }
                    }
                )
            } catch (_: SecurityException) {
                if (cont.isActive) cont.resume(ScreenCaptureResult.SecureScreenBlocked)
            } catch (e: Exception) {
                if (cont.isActive) cont.resume(ScreenCaptureResult.Unavailable(e.message ?: "Screenshot error."))
            }
        }
    }

    suspend fun captureScreenBase64(maxWidth: Int = 720, quality: Int = 65): String? =
        (captureScreenResult(maxWidth, quality) as? ScreenCaptureResult.Success)?.base64Jpeg

    private fun encodeScreenshotResult(
        screenshot: ScreenshotResult,
        maxWidth: Int,
        quality: Int
    ): String? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        val hwBuffer = screenshot.hardwareBuffer
        return try {
            val hwBitmap = Bitmap.wrapHardwareBuffer(hwBuffer, screenshot.colorSpace) ?: return null
            try {
                val swBitmap = hwBitmap.copy(Bitmap.Config.ARGB_8888, false) ?: return null
                try {
                    val outputBitmap = if (swBitmap.width > maxWidth && maxWidth > 0) {
                        val scaledHeight = ((swBitmap.height.toFloat() / swBitmap.width.toFloat()) * maxWidth)
                            .toInt()
                            .coerceAtLeast(1)
                        Bitmap.createScaledBitmap(swBitmap, maxWidth, scaledHeight, true)
                    } else {
                        swBitmap
                    }
                    try {
                        val baos = ByteArrayOutputStream()
                        outputBitmap.compress(Bitmap.CompressFormat.JPEG, quality.coerceIn(20, 95), baos)
                        Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP)
                    } finally {
                        if (outputBitmap !== swBitmap) outputBitmap.recycle()
                    }
                } finally {
                    swBitmap.recycle()
                }
            } finally {
                hwBitmap.recycle()
            }
        } catch (_: SecurityException) {
            null
        } catch (_: Exception) {
            null
        } finally {
            try {
                hwBuffer.close()
            } catch (_: Exception) {
            }
        }
    }

    suspend fun tapNode(index: Int): Boolean {
        val entry = lastIndexedNodes.firstOrNull { it.index == index } ?: return false
        val target = findClickableAncestor(entry.nodeRef) ?: entry.nodeRef
        val eventBefore = maxOf(lastWindowStateChangeMs.get(), lastContentChangeMs.get())
        val clickReturnedTrue = try { target.performAction(AccessibilityNodeInfo.ACTION_CLICK) } catch (_: Exception) { false }
        if (clickReturnedTrue) {
            // Verified Tap Fallback: wait 280ms for a real window/content event.
            // Flutter/React Native/Compose/WebView often return true without dispatching a tap.
            delay(280L)
            val eventAfter = maxOf(lastWindowStateChangeMs.get(), lastContentChangeMs.get())
            if (eventAfter > eventBefore) return true
        }
        return tapAt(entry.bounds.centerX().toFloat(), entry.bounds.centerY().toFloat())
    }

    suspend fun tapXY(normX: Int, normY: Int): Boolean {
        val b = getScreenBounds()
        val (px, py) = normToPx(normX, normY, b.width(), b.height())
        if (_isKeyboardVisible.value && py >= keyboardTopY) {
            // Avoid accidentally tapping soft keyboard keys when aiming below underlying viewport
            hideKeyboard()
            delay(200L)
        }
        return tapAt(px.toFloat(), py.toFloat())
    }

    suspend fun doubleTapXY(normX: Int, normY: Int): Boolean {
        val b = getScreenBounds()
        val (px, py) = normToPx(normX, normY, b.width(), b.height())
        val first = tapAt(px.toFloat(), py.toFloat())
        delay(95L)
        val second = tapAt(px.toFloat(), py.toFloat())
        return first && second
    }

    suspend fun longPressXY(normX: Int, normY: Int, durationMs: Long = 700L): Boolean {
        val b = getScreenBounds()
        val (px, py) = normToPx(normX, normY, b.width(), b.height())
        val path = Path().apply { moveTo(px.toFloat().coerceAtLeast(1f), py.toFloat().coerceAtLeast(1f)) }
        val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs.coerceIn(500L, 2000L))
        return dispatchGestureSuspend(GestureDescription.Builder().addStroke(stroke).build())
    }

    suspend fun swipeNorm(startNormX: Int, startNormY: Int, endNormX: Int, endNormY: Int, durationMs: Long = 320L): Boolean {
        val b = getScreenBounds()
        val (sx, sy) = normToPx(startNormX, startNormY, b.width(), b.height())
        val (ex, ey) = normToPx(endNormX, endNormY, b.width(), b.height())
        return swipe(sx.toFloat(), sy.toFloat(), ex.toFloat(), ey.toFloat(), durationMs)
    }

    suspend fun scrollToFind(
        direction: ScrollDirection,
        maxScrolls: Int = 3,
        match: (ScreenPerception) -> Boolean
    ): Boolean {
        var prevHash = PhoneControlEngine.computeScreenHash(perceiveScreen().jsonSnapshot)
        if (match(perceiveScreen())) return true
        repeat(maxScrolls.coerceIn(1, 6)) {
            scroll(direction)
            delay(650L)
            val current = perceiveScreen()
            if (match(current)) return true
            val newHash = PhoneControlEngine.computeScreenHash(current.jsonSnapshot)
            if (newHash == prevHash) return false // reached end of list
            prevHash = newHash
        }
        return false
    }

    suspend fun clickByTextOrId(query: String): Boolean {
        val needle = query.trim()
        if (needle.isEmpty()) return false
        val root = resolveTargetAppRoot() ?: return false

        val matched = findBestNode(root) { node ->
            val t = node.text?.toString().orEmpty()
            val d = node.contentDescription?.toString().orEmpty()
            val id = node.viewIdResourceName?.substringAfterLast("/").orEmpty()
            t.equals(needle, ignoreCase = true) ||
                d.equals(needle, ignoreCase = true) ||
                id.equals(needle, ignoreCase = true)
        } ?: findBestNode(root) { node ->
            val t = node.text?.toString().orEmpty()
            val d = node.contentDescription?.toString().orEmpty()
            val id = node.viewIdResourceName?.substringAfterLast("/").orEmpty()
            t.contains(needle, ignoreCase = true) ||
                d.contains(needle, ignoreCase = true) ||
                id.contains(needle, ignoreCase = true)
        } ?: return false

        val clickTarget = findClickableAncestor(matched) ?: matched
        val eventBefore = maxOf(lastWindowStateChangeMs.get(), lastContentChangeMs.get())
        val clicked = try { clickTarget.performAction(AccessibilityNodeInfo.ACTION_CLICK) } catch (_: Exception) { false }
        if (clicked) {
            delay(280L)
            val eventAfter = maxOf(lastWindowStateChangeMs.get(), lastContentChangeMs.get())
            if (eventAfter > eventBefore) return true
        }
        val rect = Rect()
        clickTarget.getBoundsInScreen(rect)
        if (rect.width() <= 0 || rect.height() <= 0) return clicked
        return tapAt(rect.centerX().toFloat(), rect.centerY().toFloat())
    }

    suspend fun tapAt(x: Float, y: Float): Boolean {
        val safeX = x.coerceAtLeast(1f)
        val safeY = y.coerceAtLeast(1f)
        val path = Path().apply { moveTo(safeX, safeY) }
        val stroke = GestureDescription.StrokeDescription(path, 0L, 65L)
        return dispatchGestureSuspend(GestureDescription.Builder().addStroke(stroke).build())
    }

    suspend fun swipe(x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Long = 320L): Boolean {
        val path = Path().apply {
            moveTo(x1.coerceAtLeast(1f), y1.coerceAtLeast(1f))
            lineTo(x2.coerceAtLeast(1f), y2.coerceAtLeast(1f))
        }
        val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs.coerceIn(80L, 1200L))
        return dispatchGestureSuspend(GestureDescription.Builder().addStroke(stroke).build())
    }

    suspend fun scroll(direction: ScrollDirection): Boolean {
        val root = resolveTargetAppRoot()
        val b = getScreenBounds()
        val w = b.width().toFloat()
        val h = b.height().toFloat()

        if (root != null && (direction == ScrollDirection.DOWN || direction == ScrollDirection.UP)) {
            val scrollable = findBestNode(root) { it.isScrollable && it.isVisibleToUser }
            if (scrollable != null) {
                val action = if (direction == ScrollDirection.DOWN) {
                    AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
                } else {
                    AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
                }
                if (try { scrollable.performAction(action) } catch (_: Exception) { false }) return true
            }
        }

        return when (direction) {
            ScrollDirection.DOWN -> swipe(w * 0.5f, h * 0.72f, w * 0.5f, h * 0.28f, 340L)
            ScrollDirection.UP -> swipe(w * 0.5f, h * 0.28f, w * 0.5f, h * 0.72f, 340L)
            ScrollDirection.LEFT -> swipe(w * 0.20f, h * 0.5f, w * 0.80f, h * 0.5f, 300L)
            ScrollDirection.RIGHT -> swipe(w * 0.80f, h * 0.5f, w * 0.20f, h * 0.5f, 300L)
        }
    }

    /**
     * 3-Tier reliable text entry:
     * 1. Click/focus -> wait 300ms -> clear if needed -> ACTION_SET_TEXT.
     * 2. Verify text actually updated; if not (WebView/WhatsApp/React Native/Unicode), paste via
     *    ClipboardManager and restore the user's previous clipboard contents afterward.
     * 3. If [submit] is true, execute ACTION_IME_ENTER (API 30+) -> visible search/send button -> top suggestion.
     */
    suspend fun typeText(
        text: String,
        clearFirst: Boolean = true,
        submit: Boolean = false
    ): Boolean {
        val root = resolveTargetAppRoot() ?: return false
        val target = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.takeIf { it.isEditable }
            ?: findBestNode(root) { it.isEditable && it.isVisibleToUser }
            ?: return false

        val inputRect = Rect()
        target.getBoundsInScreen(inputRect)

        target.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        target.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        delay(300L)

        val desiredText = if (!clearFirst) {
            val existing = target.text?.toString().orEmpty()
            if (existing.isEmpty()) text else "$existing$text"
        } else {
            // Attempt select-all + clear on fields ignoring direct replacement
            val existingLen = target.text?.length ?: 0
            if (existingLen > 0) {
                val selArgs = Bundle().apply {
                    putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, 0)
                    putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, existingLen)
                }
                target.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, selArgs)
                target.performAction(
                    AccessibilityNodeInfo.ACTION_SET_TEXT,
                    Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "") }
                )
            }
            text
        }

        // Tier 1: Direct ACTION_SET_TEXT + verification
        val setTextArgs = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, desiredText)
        }
        val tier1ReturnedTrue = target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, setTextArgs)
        delay(120L)
        val updated = refreshNodeText(target, inputRect)
        var verified = tier1ReturnedTrue && (
            desiredText.isEmpty() ||
                updated.contains(text.take(8), ignoreCase = true) ||
                updated.equals(desiredText, ignoreCase = true)
            )

        // Tier 2: Clipboard paste fallback with save & restore
        if (!verified) {
            verified = pasteWithClipboardRestore(target, text, inputRect)
        }

        if (!verified) return false
        if (submit) {
            delay(180L)
            submitSearchOrEnter(target, inputRect)
        }
        return true
    }

    private fun refreshNodeText(original: AccessibilityNodeInfo, fallbackRect: Rect): String {
        try {
            if (original.refresh()) {
                original.text?.toString()?.let { return it }
            }
        } catch (_: Exception) {
        }
        val root = resolveTargetAppRoot() ?: return ""
        val focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.takeIf { it.isEditable }
        if (focused != null) return focused.text?.toString().orEmpty()
        val sameRectNode = findBestNode(root) { n ->
            if (!n.isEditable) return@findBestNode false
            val r = Rect()
            n.getBoundsInScreen(r)
            r == fallbackRect
        }
        return sameRectNode?.text?.toString().orEmpty()
    }

    private suspend fun pasteWithClipboardRestore(
        target: AccessibilityNodeInfo,
        text: String,
        inputRect: Rect
    ): Boolean {
        return try {
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val previousClip = try {
                if (clipboard.hasPrimaryClip()) clipboard.primaryClip else null
            } catch (_: Exception) {
                null
            }
            clipboard.setPrimaryClip(ClipData.newPlainText("vesper_input", text))
            delay(80L)
            val pasted = target.performAction(AccessibilityNodeInfo.ACTION_PASTE)
            delay(180L)
            val updated = refreshNodeText(target, inputRect)
            val verified = pasted && (
                text.isEmpty() ||
                    updated.contains(text.take(8), ignoreCase = true) ||
                    updated.equals(text, ignoreCase = true)
                )
            // Restore previous clipboard cleanly (or clear on API 28+ if empty previously)
            try {
                if (previousClip != null) {
                    clipboard.setPrimaryClip(previousClip)
                } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    clipboard.clearPrimaryClip()
                }
            } catch (_: Exception) {
            }
            verified
        } catch (_: Exception) {
            false
        }
    }

    suspend fun pressEnter(): Boolean {
        val root = resolveTargetAppRoot() ?: return false
        val target = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.takeIf { it.isEditable }
            ?: findBestNode(root) { it.isEditable && it.isVisibleToUser }
            ?: return false
        val rect = Rect()
        target.getBoundsInScreen(rect)
        return submitSearchOrEnter(target, rect)
    }

    private suspend fun submitSearchOrEnter(
        originalTarget: AccessibilityNodeInfo,
        inputRect: Rect
    ): Boolean {
        val freshRoot = resolveTargetAppRoot()
        val focusedInput = freshRoot?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.takeIf { it.isEditable }
            ?: originalTarget

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            if (focusedInput.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)) {
                return true
            }
        }

        val root = freshRoot ?: return false
        val submitButton = findBestNode(root) { node ->
            if (!node.isVisibleToUser || node.isEditable) return@findBestNode false
            val bounds = Rect()
            node.getBoundsInScreen(bounds)
            if (bounds == inputRect) return@findBestNode false
            val isClickableOrAncestor = node.isClickable || findClickableAncestor(node) != null
            if (!isClickableOrAncestor) return@findBestNode false

            val resId = node.viewIdResourceName?.substringAfterLast("/")?.lowercase().orEmpty()
            val text = node.text?.toString()?.trim()?.lowercase().orEmpty()
            val desc = node.contentDescription?.toString()?.trim()?.lowercase().orEmpty()

            resId in SUBMIT_RESOURCE_IDS || text in SUBMIT_LABELS || desc in SUBMIT_LABELS
        }
        if (submitButton != null) {
            val clickable = findClickableAncestor(submitButton) ?: submitButton
            if (clickable.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
            val rect = Rect()
            clickable.getBoundsInScreen(rect)
            if (rect.width() > 0 && rect.height() > 0) {
                return tapAt(rect.centerX().toFloat(), rect.centerY().toFloat())
            }
        }

        val suggestions = collectMatchingNodes(root) { node ->
            if (!node.isVisibleToUser || node.isEditable || !node.isClickable) return@collectMatchingNodes false
            val bounds = Rect()
            node.getBoundsInScreen(bounds)
            val belowInput = bounds.top in inputRect.bottom..(inputRect.bottom + 420)
            val rowLike = bounds.height() in 30..260 && bounds.width() > 80
            belowInput && rowLike && hasVisibleLabelOrChildText(node)
        }
        val topSuggestion = suggestions.minByOrNull { node ->
            Rect().also { node.getBoundsInScreen(it) }.top
        }
        if (topSuggestion != null) {
            if (topSuggestion.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
            val rect = Rect()
            topSuggestion.getBoundsInScreen(rect)
            if (rect.width() > 0 && rect.height() > 0) {
                return tapAt(rect.centerX().toFloat(), rect.centerY().toFloat())
            }
        }
        return false
    }

    private fun hasVisibleLabelOrChildText(node: AccessibilityNodeInfo): Boolean {
        if (!node.text.isNullOrBlank() || !node.contentDescription.isNullOrBlank()) return true
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            if (!child.text.isNullOrBlank() || !child.contentDescription.isNullOrBlank()) return true
        }
        return false
    }

    /** Dismisses the soft keyboard ONLY when it is actually visible on screen. */
    fun hideKeyboard(): Boolean {
        refreshKeyboardState()
        return if (_isKeyboardVisible.value) {
            performGlobalAction(GLOBAL_ACTION_BACK)
        } else {
            false
        }
    }

    fun performGlobal(key: GlobalKey): Boolean {
        val action = when (key) {
            GlobalKey.BACK -> GLOBAL_ACTION_BACK
            GlobalKey.HOME -> GLOBAL_ACTION_HOME
            GlobalKey.RECENTS -> GLOBAL_ACTION_RECENTS
            GlobalKey.NOTIFICATIONS -> GLOBAL_ACTION_NOTIFICATIONS
            GlobalKey.QUICK_SETTINGS -> GLOBAL_ACTION_QUICK_SETTINGS
            GlobalKey.LOCK_SCREEN -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) GLOBAL_ACTION_LOCK_SCREEN else return false
            GlobalKey.TAKE_SCREENSHOT -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) GLOBAL_ACTION_TAKE_SCREENSHOT else return false
        }
        return performGlobalAction(action)
    }

    private suspend fun dispatchGestureSuspend(gesture: GestureDescription): Boolean =
        gestureMutex.withLock {
            val firstAttempt = dispatchGestureOnce(gesture)
            if (firstAttempt) return@withLock true
            // Retry once if cancelled by a transient touch or screen transition
            delay(120L)
            dispatchGestureOnce(gesture)
        }

    private suspend fun dispatchGestureOnce(gesture: GestureDescription): Boolean {
        val result = withTimeoutOrNull(1500L) {
            suspendCancellableCoroutine { cont ->
                val dispatched = dispatchGesture(
                    gesture,
                    object : GestureResultCallback() {
                        override fun onCompleted(gestureDescription: GestureDescription?) {
                            if (cont.isActive) cont.resume(true)
                        }

                        override fun onCancelled(gestureDescription: GestureDescription?) {
                            if (cont.isActive) cont.resume(false)
                        }
                    },
                    mainHandler
                )
                if (!dispatched && cont.isActive) cont.resume(false)
            }
        }
        return result ?: false
    }

    private fun bubbleChildLabels(node: AccessibilityNodeInfo): String {
        val labels = LinkedHashSet<String>()
        fun collect(cur: AccessibilityNodeInfo, depth: Int) {
            if (depth > 2 || labels.size >= 3) return
            val t = cur.text?.toString()?.trim().orEmpty()
            if (t.isNotEmpty()) labels += t.take(36)
            val d = cur.contentDescription?.toString()?.trim().orEmpty()
            if (d.isNotEmpty() && d != t) labels += d.take(36)
            if (depth < 2) {
                for (i in 0 until cur.childCount) {
                    cur.getChild(i)?.let { collect(it, depth + 1) }
                }
            }
        }
        for (i in 0 until node.childCount) {
            node.getChild(i)?.let { collect(it, 1) }
        }
        return labels.joinToString(" • ").take(72)
    }

    private fun findBestNode(
        root: AccessibilityNodeInfo,
        predicate: (AccessibilityNodeInfo) -> Boolean
    ): AccessibilityNodeInfo? {
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var visited = 0
        while (queue.isNotEmpty() && visited < MAX_VISIT_NODES) {
            val node = queue.removeFirst()
            visited++
            if (node.isVisibleToUser && predicate(node)) return node
            for (i in 0 until node.childCount) {
                node.getChild(i)?.let { queue.add(it) }
            }
        }
        return null
    }

    private fun collectMatchingNodes(
        root: AccessibilityNodeInfo,
        predicate: (AccessibilityNodeInfo) -> Boolean
    ): List<AccessibilityNodeInfo> {
        val matches = mutableListOf<AccessibilityNodeInfo>()
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var visited = 0
        while (queue.isNotEmpty() && visited < MAX_VISIT_NODES) {
            val node = queue.removeFirst()
            visited++
            if (node.isVisibleToUser && predicate(node)) matches += node
            for (i in 0 until node.childCount) {
                node.getChild(i)?.let { queue.add(it) }
            }
        }
        return matches
    }

    private fun findClickableAncestor(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        var cur = node
        var depth = 0
        while (cur != null && depth < 6) {
            if (cur.isClickable) return cur
            cur = cur.parent
            depth++
        }
        return null
    }

    companion object {
        const val MAX_TREE_NODES = WindowNodeExtractor.DEFAULT_PLANNER_NODES
        const val MAX_VISIT_NODES = WindowNodeExtractor.MAX_VISITED_NODES
        const val SCREENSHOT_COOLDOWN_MS = 1150L

        private val SUBMIT_RESOURCE_IDS = setOf(
            "search_go_btn", "search_btn", "search_mag_icon",
            "send_button", "send_btn", "submit_button", "entry_send"
        )

        private val SUBMIT_LABELS = setOf("search", "go", "send", "submit")

        @Volatile
        var instance: VesperAccessibilityService? = null
            private set

        private val _isConnected = MutableStateFlow(false)
        val isConnected: StateFlow<Boolean> = _isConnected.asStateFlow()

        private val _isKeyboardVisible = MutableStateFlow(false)
        val isKeyboardVisible: StateFlow<Boolean> = _isKeyboardVisible.asStateFlow()

        private val _currentPackageName = MutableStateFlow("")
        val currentPackageName: StateFlow<String> = _currentPackageName.asStateFlow()

        fun isServiceActive(): Boolean = instance != null && _isConnected.value

        /** True only when the service is bound AND can see at least one active accessibility window. */
        fun isServiceHealthy(): Boolean {
            val svc = instance ?: return false
            if (!_isConnected.value) return false
            return try {
                svc.rootInActiveWindow != null || svc.windows.isNotEmpty()
            } catch (_: Exception) {
                false
            }
        }

        /** Pure helper: rejects VESPER's own package and blank/empty overlay windows. */
        fun shouldAcceptWindowPackage(candidatePackage: String, ownPackage: String): Boolean =
            WindowNodeExtractor.shouldAcceptWindowPackage(candidatePackage, ownPackage)

        /** Pure helper: enforces 1150ms minimum screenshot cooldown. */
        fun shouldThrottleScreenshot(nowMs: Long, lastCaptureMs: Long, cooldownMs: Long = SCREENSHOT_COOLDOWN_MS): Boolean {
            if (lastCaptureMs <= 0L) return false
            return (nowMs - lastCaptureMs) < cooldownMs
        }

        /** Pure helper: maps normalized 0..1000 coordinates to exact physical pixels. */
        fun normToPx(normX: Int, normY: Int, screenWidth: Int, screenHeight: Int): Pair<Int, Int> =
            WindowNodeExtractor.normToPx(normX, normY, screenWidth, screenHeight)

        /** Pure helper: maps physical pixels to normalized 0..1000 coordinates. */
        fun pxToNorm(px: Int, py: Int, screenWidth: Int, screenHeight: Int): Pair<Int, Int> =
            WindowNodeExtractor.pxToNorm(px, py, screenWidth, screenHeight)
    }
}
