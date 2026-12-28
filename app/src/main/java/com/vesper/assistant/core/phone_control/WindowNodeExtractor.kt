package com.vesper.assistant.core.phone_control

import kotlin.math.roundToInt

/**
 * Pure, unit-testable helper for window package filtering, normalized 0..1000 screen coordinate
 * conversion, and compact UI node formatting used by VesperAccessibilityService.
 */
object WindowNodeExtractor {

    /** Rejects blank/overlay packages and VESPER's own package to prevent self-interference. */
    fun shouldAcceptWindowPackage(candidatePackage: String, ownPackage: String): Boolean {
        val trimmed = candidatePackage.trim()
        if (trimmed.isEmpty()) return false
        return trimmed != ownPackage
    }

    /** Maps normalized 0..1000 coordinates to exact clamped physical screen pixels. */
    fun normToPx(normX: Int, normY: Int, screenWidth: Int, screenHeight: Int): Pair<Int, Int> {
        val w = screenWidth.coerceAtLeast(1)
        val h = screenHeight.coerceAtLeast(1)
        val px = ((normX.coerceIn(0, 1000) / 1000f) * w).roundToInt().coerceIn(0, w - 1)
        val py = ((normY.coerceIn(0, 1000) / 1000f) * h).roundToInt().coerceIn(0, h - 1)
        return px to py
    }

    /** Maps physical screen pixels to normalized 0..1000 coordinates. */
    fun pxToNorm(px: Int, py: Int, screenWidth: Int, screenHeight: Int): Pair<Int, Int> {
        val w = screenWidth.coerceAtLeast(1)
        val h = screenHeight.coerceAtLeast(1)
        val nx = ((px.toFloat() / w) * 1000f).roundToInt().coerceIn(0, 1000)
        val ny = ((py.toFloat() / h) * 1000f).roundToInt().coerceIn(0, 1000)
        return nx to ny
    }

    /** Returns true only for interactive or labeled nodes, pruning empty layout wrappers. */
    fun isMeaningfulNode(
        clickable: Boolean,
        editable: Boolean,
        scrollable: Boolean,
        checkable: Boolean,
        text: String,
        desc: String
    ): Boolean = clickable || editable || scrollable || checkable || text.isNotEmpty() || desc.isNotEmpty()

    /** Returns true for Android system permission or package installer dialogs that should stay readable. */
    fun isAllowedSystemDialog(pkg: String): Boolean {
        val lower = pkg.trim().lowercase()
        return lower == "android" ||
            lower.contains("permissioncontroller") ||
            lower.contains("packageinstaller")
    }

    /** Rejects tiny PiP/floating utility windows narrower than 45% of screen width. */
    fun isWindowTooSmallPiP(windowWidthPx: Int, screenWidthPx: Int, pkg: String): Boolean {
        if (isAllowedSystemDialog(pkg)) return false
        if (screenWidthPx <= 0 || windowWidthPx <= 0) return false
        return (windowWidthPx.toFloat() / screenWidthPx.toFloat()) < MIN_APP_WINDOW_WIDTH_RATIO
    }

    /** Detects WebView / Canvas / cross-platform renderers needing vision fallback. */
    fun isWebViewOrCanvasClass(className: String): Boolean {
        val lower = className.lowercase()
        return lower.contains("webview") ||
            lower.contains("surfaceview") ||
            lower.contains("textureview") ||
            lower.contains("flutterview") ||
            lower.contains("reactrootview")
    }

    /** Formats a single indexed node into the compact planner perception line format. */
    fun formatCompactNodeLine(
        index: Int,
        role: String,
        text: String,
        desc: String,
        shortId: String,
        flags: String,
        normX: Int,
        normY: Int
    ): String {
        val label = when {
            text.isNotEmpty() && desc.isNotEmpty() && text != desc -> "$text ($desc)"
            text.isNotEmpty() -> text
            desc.isNotEmpty() -> desc
            else -> ""
        }
        return "[$index] $role | ${label.ifEmpty { "-" }} | ${shortId.ifEmpty { "-" }} | ${flags.ifEmpty { "-" }} | ($normX,$normY)"
    }

    /** Avoids unsafe AccessibilityNodeInfo.recycle() calls on Android 13+ (API 33+). */
    fun shouldRecycleNode(sdkInt: Int): Boolean = sdkInt < 33

    /**
     * Computes a lightweight deterministic same-app screen fingerprint so multi-action
     * batches abort immediately when a modal, dialog, or new view opens in the same package.
     */
    fun computeScreenFingerprint(
        packageName: String,
        nodeLabels: List<String>,
        interactiveCount: Int
    ): String {
        val sample = nodeLabels.asSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .take(8)
            .joinToString("|")
        return "${packageName.trim().lowercase()}#$interactiveCount#${sample.hashCode()}"
    }

    const val MAX_TREE_DEPTH = 25
    const val MAX_VISITED_NODES = 800
    const val DEFAULT_PLANNER_NODES = 35
    const val MIN_APP_WINDOW_WIDTH_RATIO = 0.45f
}
