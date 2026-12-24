package com.stockquickjump

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.graphics.Bitmap
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions

class StockJumpAccessibilityService : AccessibilityService() {
    private val handler = Handler(Looper.getMainLooper())
    private var attempted = false
    private var lastJumpAt = 0L
    private var lastCode: String? = null
    private var lastOcrAt = 0L
    private val textRecognizer by lazy {
        TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        StockResolver.initialize(applicationContext)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        event ?: return
        val pkg = event.packageName?.toString() ?: return
        if (pkg == packageName) return

        // Long-press plus text-selection events cover more editors/readers (e.g. WPS).
        if (event.eventType == AccessibilityEvent.TYPE_VIEW_LONG_CLICKED ||
            event.eventType == AccessibilityEvent.TYPE_VIEW_TEXT_SELECTION_CHANGED) {
            handleTextEvent(event)
            return
        }

        // Image taps are not consistently exposed as ImageView: many apps wrap photos
        // in clickable containers. Inspect the clicked node, its ancestors and descendants.
        // Also OCR textless clickable nodes as a fallback for photo cards/viewers.
        if (event.eventType == AccessibilityEvent.TYPE_VIEW_CLICKED) {
            val source = event.source
            if (isImageNodeInHierarchy(source) ||
                (source != null && source.isClickable &&
                    source.text.isNullOrBlank() &&
                    source.contentDescription.isNullOrBlank())) {
                requestOcrScreenshot()
                return
            }
        }

        // Once the stock app becomes active, perform its search workflow.
        if (pkg != "com.hexin.plat.android") return
        val code = getSharedPreferences("jump", MODE_PRIVATE)
            .getString("pending_code", null) ?: return
        if (attempted) return
        attempted = true
        handler.postDelayed({ runSearch(code) }, 900)
    }

    private fun handleTextEvent(event: AccessibilityEvent) {
        val candidates = mutableListOf<String>()
        event.text?.forEach { candidates.add(it?.toString().orEmpty()) }
        event.contentDescription?.toString()?.let { candidates.add(it) }
        event.beforeText?.toString()?.let { candidates.add(it) }
        event.source?.let { source ->
            collectNodeText(source, candidates, 0)
            // Some editors expose the selected text only on a parent text node.
            var parent = source.parent
            var depth = 0
            while (parent != null && depth < 3) {
                parent.text?.toString()?.let { candidates.add(it) }
                parent.contentDescription?.toString()?.let { candidates.add(it) }
                parent = parent.parent
                depth++
            }
        }
        val found = candidates.asSequence().mapNotNull { StockResolver.resolve(it) }.firstOrNull()
            ?: return
        jumpToStock(found.second)
    }

    private fun isImageNodeInHierarchy(node: AccessibilityNodeInfo?): Boolean {
        if (node == null) return false
        fun matches(n: AccessibilityNodeInfo): Boolean {
            val cls = n.className?.toString().orEmpty()
            val desc = n.contentDescription?.toString().orEmpty()
            return cls.contains("Image", ignoreCase = true) ||
                cls.contains("Photo", ignoreCase = true) ||
                desc.contains("图片") || desc.contains("照片") ||
                desc.contains("相册") || desc.contains("图像")
        }
        if (matches(node)) return true
        var parent = node.parent
        var depth = 0
        while (parent != null && depth < 4) {
            if (matches(parent)) return true
            parent = parent.parent
            depth++
        }
        fun hasImageChild(n: AccessibilityNodeInfo, depth: Int): Boolean {
            if (depth >= 3) return false
            for (i in 0 until n.childCount) {
                val child = n.getChild(i) ?: continue
                if (matches(child) || hasImageChild(child, depth + 1)) return true
            }
            return false
        }
        return hasImageChild(node, 0)
    }

    private fun requestOcrScreenshot() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - lastOcrAt < 1800) return
        lastOcrAt = now
        handler.postDelayed({
            takeScreenshot(Display.DEFAULT_DISPLAY, mainExecutor, object : TakeScreenshotCallback {
                override fun onSuccess(result: ScreenshotResult) {
                    val bitmap = Bitmap.wrapHardwareBuffer(result.hardwareBuffer, result.colorSpace)
                        ?.copy(Bitmap.Config.ARGB_8888, false)
                    result.hardwareBuffer.close()
                    if (bitmap == null) return
                    textRecognizer.process(InputImage.fromBitmap(bitmap, 0))
                        .addOnSuccessListener { visionText ->
                            StockResolver.resolve(visionText.text)?.let { jumpToStock(it.second) }
                        }
                        .addOnCompleteListener { bitmap.recycle() }
                }
                override fun onFailure(errorCode: Int) {
                    // The app may block screenshots; leave the current screen untouched.
                }
            })
        }, 650)
    }

    private fun jumpToStock(code: String) {
        val now = android.os.SystemClock.elapsedRealtime()
        if (code == lastCode && now - lastJumpAt < 1800) return
        lastCode = code
        lastJumpAt = now
        getSharedPreferences("jump", MODE_PRIVATE).edit().putString("pending_code", code).apply()
        val launch = packageManager.getLaunchIntentForPackage("com.hexin.plat.android") ?: return
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        startActivity(launch)
    }

    private fun collectNodeText(node: AccessibilityNodeInfo, out: MutableList<String>, depth: Int) {
        if (depth >= 5) return
        node.text?.toString()?.let { out.add(it) }
        node.contentDescription?.toString()?.let { out.add(it) }
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            collectNodeText(child, out, depth + 1)
        }
    }

    private fun runSearch(code: String) {
        val root = rootInActiveWindow ?: run { attempted = false; return }
        val labels = listOf("搜索", "搜股票", "查找")
        var searchNode: AccessibilityNodeInfo? = null
        for (label in labels) {
            val nodes = root.findAccessibilityNodeInfosByText(label)
            searchNode = nodes.firstOrNull { it.isClickable } ?: nodes.firstOrNull()
            if (searchNode != null) break
        }
        if (searchNode != null) {
            var clickable: AccessibilityNodeInfo? = searchNode
            while (clickable != null && !clickable.isClickable) clickable = clickable.parent
            clickable?.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        }
        handler.postDelayed({
            val currentRoot = rootInActiveWindow
            val edit = findEditable(currentRoot)
            if (edit != null) {
                edit.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
                edit.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
                    putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, code)
                })
                handler.postDelayed({ clickCodeResult(code) }, 700)
            } else {
                attempted = false
            }
        }, 600)
    }

    private fun findEditable(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        if (node == null) return null
        if (node.isEditable) return node
        for (i in 0 until node.childCount) findEditable(node.getChild(i))?.let { return it }
        return null
    }

    private fun clickCodeResult(code: String) {
        val root = rootInActiveWindow ?: run { attempted = false; return }
        val nodes = root.findAccessibilityNodeInfosByText(code)
        nodes.firstOrNull { it.isClickable }?.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        getSharedPreferences("jump", MODE_PRIVATE).edit().remove("pending_code").apply()
        attempted = false
    }

    override fun onInterrupt() { attempted = false }
}
