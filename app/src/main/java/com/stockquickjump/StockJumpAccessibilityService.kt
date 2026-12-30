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
    private val conceptOverlay by lazy { ConceptOverlay(this) }
    private val marketOverlay by lazy { FloatingMarketOverlay(this, { code -> jumpToStock(code) }, { detectCurrentStock() }, { returnToSourceApp() }) }
    private var lastConceptCode: String? = null
    private var lastConceptAt = 0L
    private var attempted = false
    private var lastJumpAt = 0L
    private var lastCode: String? = null
    private var lastOcrAt = 0L
    @Volatile private var lastTitleOcrStock: Pair<String, String>? = null
    private var lastExternalPackage: String? = null
    private var returnPackage: String? = null
    private var lastSelectedStock: Pair<String, String>? = null
    private val stockPackage = "com.hexin.plat.android"
    private val textRecognizer by lazy {
        TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        StockResolver.initialize(applicationContext)
        marketOverlay.attach()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        event ?: return
        val pkg = event.packageName?.toString() ?: return
        if (pkg == packageName) return

        // Keep the controls pinned to the right in every app. A stock tap from
        // WeChat/other apps must not remove the overlay before the user can read it.
        marketOverlay.attach()

        // Stock-title taps are no longer intercepted. The user opens the floating
        // intelligence panel explicitly, preserving Tonghuashun original gestures.

        if (event.eventType == AccessibilityEvent.TYPE_VIEW_LONG_CLICKED ||
            event.eventType == AccessibilityEvent.TYPE_VIEW_TEXT_SELECTION_CHANGED) {
            handleTextEvent(event)
            return
        }

        if (event.eventType == AccessibilityEvent.TYPE_VIEW_CLICKED && pkg != stockPackage) {
            // Directly tapping a stock name/code in another app should work too.
            // Only act when the clicked node (or its nearby text parent) resolves
            // to a known A-share; ordinary text and unrelated links remain untouched.
            val source = event.source
            val clickedText = mutableListOf<String>()
            event.text?.forEach { clickedText.add(it?.toString().orEmpty()) }
            event.contentDescription?.toString()?.let { clickedText.add(it) }
            source?.let { node ->
                collectNodeText(node, clickedText, 0)
                var parent = node.parent
                var depth = 0
                while (parent != null && depth < 3) {
                    parent.text?.toString()?.let { clickedText.add(it) }
                    parent.contentDescription?.toString()?.let { clickedText.add(it) }
                    parent = parent.parent
                    depth++
                }
            }
            val tappedStock = clickedText.asSequence()
                .mapNotNull { StockResolver.resolve(it) }
                .firstOrNull()
            if (tappedStock != null) {
                lastExternalPackage = pkg
                if (returnPackage == null) returnPackage = pkg
                lastSelectedStock = tappedStock
                jumpToStock(tappedStock.second)
                return
            }

            if (isImageNodeInHierarchy(source) ||
                (source != null && source.isClickable &&
                    source.text.isNullOrBlank() &&
                    source.contentDescription.isNullOrBlank())) {
                lastExternalPackage = pkg
                if (returnPackage == null) returnPackage = pkg
                requestOcrScreenshot()
                return
            }
        }

        // OCR only the fixed quote-title strip while Tonghuashun is visible.
        // Some versions draw the title as a canvas, so accessibility text is empty.
        if (pkg == stockPackage && event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            lastTitleOcrStock = null
        }
        if (pkg == stockPackage && event.eventType in setOf(
                AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED,
                AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED,
                AccessibilityEvent.TYPE_VIEW_SCROLLED
            )) {
            requestTitleStripOcr()
        }

        // Only start an externally requested search when Tonghuashun is opened or
        // brought to the foreground. Never start searching because the user tapped
        // something inside Tonghuashun (especially the stock title).
        if (pkg == stockPackage &&
            event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            val code = getSharedPreferences("jump", MODE_PRIVATE)
                .getString("pending_code", null) ?: return
            if (attempted) return
            attempted = true
            handler.postDelayed({ runSearch(code) }, 650)
        }
    }

    private fun handleTonghuashunTitleClick(event: AccessibilityEvent) {
        val display = resources.displayMetrics
        val screenHeight = display.heightPixels
        val screenWidth = display.widthPixels

        // Match only the compact quote-title strip visible in the supplied screenshot.
        fun isQuoteTitleNode(node: AccessibilityNodeInfo): Boolean {
            val bounds = android.graphics.Rect()
            node.getBoundsInScreen(bounds)
            return bounds.width() > 0 && bounds.height() > 0 &&
                bounds.top >= screenHeight * 0.035f &&
                bounds.bottom <= screenHeight * 0.15f &&
                bounds.height() <= screenHeight * 0.08f &&
                bounds.width() <= screenWidth * 0.85f
        }

        val candidates = mutableListOf<String>()
        event.text?.forEach { candidates.add(it?.toString().orEmpty()) }
        event.contentDescription?.toString()?.let { candidates.add(it) }

        var node = event.source
        var depth = 0
        while (node != null && depth < 4) {
            if (isQuoteTitleNode(node)) {
                node.text?.toString()?.let { candidates.add(it) }
                node.contentDescription?.toString()?.let { candidates.add(it) }
            }
            node = node.parent
            depth++
        }

        // A title tap may be reported on a generic header node with no text.
        // Search the window tree, accepting text only inside the title strip;
        // first stock rows in 自选股/持仓股 sit below this fixed area.
        val root = findTonghuashunRoot()
        fun scanTitleNodes(current: AccessibilityNodeInfo?, level: Int, visited: IntArray) {
            if (current == null || level > 16 || visited[0] >= 900) return
            visited[0]++
            if (isQuoteTitleNode(current)) {
                current.text?.toString()?.let { candidates.add(it) }
                current.contentDescription?.toString()?.let { candidates.add(it) }
            }
            for (i in 0 until current.childCount) {
                scanTitleNodes(current.getChild(i), level + 1, visited)
                if (visited[0] >= 900) break
            }
        }
        scanTitleNodes(root, 0, intArrayOf(0))

        val found = candidates.asSequence()
            .mapNotNull { StockResolver.resolve(it) }
            .distinctBy { it.second }
            .firstOrNull() ?: return

        val now = android.os.SystemClock.elapsedRealtime()
        if (found.second == lastConceptCode && now - lastConceptAt < 2500) return
        lastConceptCode = found.second
        lastConceptAt = now
        ConceptDataRepository.load(found.second) { result ->
            if (result != null) conceptOverlay.show(result)
            else conceptOverlay.showLookupFailed(found.first, found.second)
        }
    }


    private fun detectCurrentStock(): Pair<String, String>? {
        // The OCR cache must remain usable even if Tonghuashun exposes no
        // accessibility root for its custom-drawn quote header.
        val root = findTonghuashunRoot()
        val screenHeight = resources.displayMetrics.heightPixels
        val titleCandidates = mutableListOf<String>()
        fun scan(node: AccessibilityNodeInfo?, depth: Int) {
            if (node == null || depth > 22) return
            val bounds = android.graphics.Rect()
            node.getBoundsInScreen(bounds)
            val text = node.text?.toString()
            val desc = node.contentDescription?.toString()
            // Only accept text from the stock quote title strip. Never scan the
            // quote list/body: it may contain many unrelated stock codes.
            if (bounds.height() > 0 &&
                bounds.top >= screenHeight * 0.015f &&
                bounds.bottom <= screenHeight * 0.24f) {
                if (!text.isNullOrBlank()) titleCandidates.add(text)
                if (!desc.isNullOrBlank()) titleCandidates.add(desc)
            }
            for (i in 0 until node.childCount) scan(node.getChild(i), depth + 1)
        }
        if (root != null) scan(root, 0)
        // Prefer a real company name from the accessibility tree or OCR.
        // A code-only accessibility node must not mask a better OCR result.
        val treeMatches = titleCandidates.asSequence()
            .mapNotNull { StockResolver.resolve(it) }
            .distinctBy { it.second }
            .toList()
        val ocrMatch = lastTitleOcrStock
        if (ocrMatch != null && !ocrMatch.first.startsWith("股票 ")) return ocrMatch
        treeMatches.firstOrNull { !it.first.startsWith("股票 ") }?.let { return it }
        return treeMatches.firstOrNull() ?: ocrMatch
    }

    private fun handleTextEvent(event: AccessibilityEvent) {
        event.packageName?.toString()?.takeIf { it != stockPackage && it != packageName }?.let { lastExternalPackage = it }
        val candidates = mutableListOf<String>()
        event.text?.forEach { candidates.add(it?.toString().orEmpty()) }
        event.contentDescription?.toString()?.let { candidates.add(it) }
        event.beforeText?.toString()?.let { candidates.add(it) }
        event.source?.let { source ->
            collectNodeText(source, candidates, 0)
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
        if (returnPackage == null) returnPackage = event.packageName?.toString()
        lastSelectedStock = found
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


    /**
     * Reads only the fixed stock-title band shown at the top of Tonghuashun.
     * This avoids matching unrelated stock names in watchlists or quote lists.
     */
    private fun requestTitleStripOcr() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - lastOcrAt < 1400L) return
        lastOcrAt = now
        takeScreenshot(Display.DEFAULT_DISPLAY, mainExecutor, object : TakeScreenshotCallback {
            override fun onSuccess(result: ScreenshotResult) {
                val bitmap = Bitmap.wrapHardwareBuffer(result.hardwareBuffer, result.colorSpace)
                    ?.copy(Bitmap.Config.ARGB_8888, false)
                result.hardwareBuffer.close()
                if (bitmap == null) return

                // Portrait Tonghuashun quote header: the name and code are immediately
                // below the status bar (about 5.5%-10% of the full screenshot height).
                // Do not use the old 17%-39% crop: that lands in the quote/price area.
                val left = (bitmap.width * 0.28f).toInt().coerceIn(0, bitmap.width - 1)
                val right = (bitmap.width * 0.76f).toInt().coerceIn(left + 1, bitmap.width)
                val top = (bitmap.height * 0.045f).toInt().coerceIn(0, bitmap.height - 1)
                val bottom = (bitmap.height * 0.12f).toInt().coerceIn(top + 1, bitmap.height)
                val strip = Bitmap.createBitmap(bitmap, left, top, right - left, bottom - top)
                bitmap.recycle()

                textRecognizer.process(InputImage.fromBitmap(strip, 0))
                    .addOnSuccessListener { visionText ->
                        // Resolve by the company name or six-digit code visible in
                        // the title strip. The downstream ladder lookup still uses
                        // the resolved stock name to match Kanpanba's name-only list.
                        val found = StockResolver.resolve(visionText.text)
                        if (found != null) lastTitleOcrStock = found
                    }
                    .addOnCompleteListener { strip.recycle() }
            }

            override fun onFailure(errorCode: Int) { }
        })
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
                override fun onFailure(errorCode: Int) { }
            })
        }, 650)
    }

    private fun returnToSourceApp() {
        marketOverlay.setReturnVisible(false)
        // Tonghuashun was opened on top of the source app. A single system Back
        // unwinds that navigation stack to the exact prior activity/page; launching
        // the source app's launcher intent would reset it to its home screen.
        performGlobalAction(GLOBAL_ACTION_BACK)
    }

    private fun jumpToStock(code: String) {
        // Once a stock is selected, remove the information popup so it never
        // covers the K-line chart. The small right-side controls remain visible.
        marketOverlay.closeForStockJump()
        val now = android.os.SystemClock.elapsedRealtime()
        if (code == lastCode && now - lastJumpAt < 1800) return
        lastCode = code
        lastJumpAt = now
        getSharedPreferences("jump", MODE_PRIVATE).edit().putString("pending_code", code).apply()

        val existingRoot = findTonghuashunRoot()
        if (existingRoot != null) {
            attempted = true
            handler.postDelayed({ runSearch(code) }, 250)
            return
        }

        attempted = false
        val launch = packageManager.getLaunchIntentForPackage(stockPackage) ?: return
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        startActivity(launch)
    }

    // AccessibilityService.windows exposes the individual panes on supported Android builds.
    private fun findTonghuashunRoot(): AccessibilityNodeInfo? {
        try {
            for (window in windows) {
                val root = window.root ?: continue
                if (root.packageName?.toString() == stockPackage) return root
            }
        } catch (_: Exception) { }
        return rootInActiveWindow?.takeIf { it.packageName?.toString() == stockPackage }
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

    private fun clickableAncestor(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        var current = node
        var depth = 0
        while (current != null && depth < 6) {
            if (current.isClickable) return current
            current = current.parent
            depth++
        }
        return null
    }

    private fun runSearch(code: String) {
        val root = findTonghuashunRoot() ?: run { attempted = false; return }
        val editAlreadyVisible = findEditable(root)
        if (editAlreadyVisible != null) {
            enterSearchCode(code)
            return
        }

        val labels = listOf("搜索", "搜股票", "查找")
        var searchNode: AccessibilityNodeInfo? = null
        for (label in labels) {
            val nodes = root.findAccessibilityNodeInfosByText(label)
            searchNode = nodes.firstOrNull { clickableAncestor(it) != null } ?: nodes.firstOrNull()
            if (searchNode != null) break
        }
        val clickTarget = clickableAncestor(searchNode) ?: searchNode
        if (clickTarget == null || !clickTarget.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
            attempted = false
            return
        }
        handler.postDelayed({ enterSearchCode(code) }, 650)
    }

    private fun enterSearchCode(code: String) {
        val root = findTonghuashunRoot() ?: run { attempted = false; return }
        val edit = findEditable(root)
        if (edit == null) {
            attempted = false
            return
        }
        edit.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        edit.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, code)
        })
        handler.postDelayed({ clickCodeResult(code, 0) }, 900)
    }

    private fun findEditable(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        if (node == null) return null
        if (node.isEditable) return node
        for (i in 0 until node.childCount) {
            findEditable(node.getChild(i))?.let { return it }
        }
        return null
    }

    private fun clickCodeResult(code: String, retry: Int) {
        val root = findTonghuashunRoot() ?: run { attempted = false; return }
        val nodes = root.findAccessibilityNodeInfosByText(code)
        // Do not click the search EditText itself: it also contains the six-digit
        // code and was previously mistaken for the quote result row.
        val matching = nodes.firstOrNull { node ->
            !node.isEditable &&
                (node.text?.toString()?.contains(code) == true ||
                    node.contentDescription?.toString()?.contains(code) == true) &&
                clickableAncestor(node) != null
        } ?: nodes.firstOrNull { node ->
            !node.isEditable && (node.text?.toString()?.contains(code) == true ||
                node.contentDescription?.toString()?.contains(code) == true)
        }
        val target = clickableAncestor(matching) ?: matching
        if (target == null || !target.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
            if (retry < 5) {
                handler.postDelayed({ clickCodeResult(code, retry + 1) }, 450)
            } else {
                attempted = false
            }
            return
        }

        // Selecting the matching quote row opens its stock detail. Then explicitly
        // choose the 日K tab so the workflow ends on the daily candlestick chart.
        handler.postDelayed({ selectDailyKline(0) }, 1100)
    }

    private fun selectDailyKline(retry: Int) {
        val root = findTonghuashunRoot()
        if (root == null) {
            finishWorkflow()
            return
        }
        val labels = listOf("日K", "日线")
        for (label in labels) {
            val nodes = root.findAccessibilityNodeInfosByText(label)
            val node = nodes.firstOrNull()
            val target = clickableAncestor(node) ?: node
            if (target != null && target.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                finishWorkflow()
                return
            }
        }
        // Some versions open the quote detail directly on the daily K-line view and
        // do not expose the selected tab as a clickable accessibility node.
        if (retry < 4) {
            handler.postDelayed({ selectDailyKline(retry + 1) }, 500)
        } else {
            finishWorkflow()
        }
    }

    private fun finishWorkflow() {
        getSharedPreferences("jump", MODE_PRIVATE).edit().remove("pending_code").apply()
        attempted = false
        // The return shortcut appears only after the quote workflow has finished.
        marketOverlay.setReturnVisible(true)
    }

    override fun onInterrupt() { attempted = false }
}
