package com.stockquickjump

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.Bundle
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

class StockJumpAccessibilityService : AccessibilityService() {
    private val handler = Handler(Looper.getMainLooper())
    private var attempted = false
    private var lastWechatJumpAt = 0L
    private var lastWechatCode: String? = null

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        event ?: return
        val packageName = event.packageName?.toString() ?: return

        // 微信长按消息时，尝试从长按目标节点读取股票名称或代码。
        if (packageName == "com.tencent.mm" &&
            event.eventType == AccessibilityEvent.TYPE_VIEW_LONG_CLICKED) {
            handleWechatLongPress(event)
            return
        }

        // 切换到同花顺后，继续执行自动搜索。
        if (packageName != "com.hexin.plat.android") return
        val code = getSharedPreferences("jump", MODE_PRIVATE)
            .getString("pending_code", null) ?: return
        if (attempted) return
        attempted = true
        handler.postDelayed({ runSearch(code) }, 900)
    }

    private fun handleWechatLongPress(event: AccessibilityEvent) {
        val candidates = mutableListOf<String>()
        event.text?.forEach { candidates.add(it?.toString().orEmpty()) }
        event.contentDescription?.toString()?.let { candidates.add(it) }

        val source = event.source
        if (source != null) {
            source.text?.toString()?.let { candidates.add(it) }
            source.contentDescription?.toString()?.let { candidates.add(it) }
            // 某些微信版本把文字放在长按节点的子节点中。
            collectNodeText(source, candidates, 0)
        }

        val found = candidates.asSequence()
            .mapNotNull { StockResolver.resolve(it) }
            .firstOrNull() ?: return

        val now = android.os.SystemClock.elapsedRealtime()
        if (found.second == lastWechatCode && now - lastWechatJumpAt < 1800) return
        lastWechatCode = found.second
        lastWechatJumpAt = now

        getSharedPreferences("jump", MODE_PRIVATE).edit()
            .putString("pending_code", found.second).apply()
        val launch = packageManager.getLaunchIntentForPackage("com.hexin.plat.android")
            ?: return
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        startActivity(launch)
    }

    private fun collectNodeText(node: AccessibilityNodeInfo, out: MutableList<String>, depth: Int) {
        if (depth >= 2) return
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            child.text?.toString()?.let { out.add(it) }
            child.contentDescription?.toString()?.let { out.add(it) }
            collectNodeText(child, out, depth + 1)
        }
    }

    private fun runSearch(code: String) {
        val root = rootInActiveWindow ?: run { attempted = false; return }
        val candidates = listOf("搜索", "搜股票", "查找")
        var searchNode: AccessibilityNodeInfo? = null
        for (label in candidates) {
            val nodes = root.findAccessibilityNodeInfosByText(label)
            searchNode = nodes.firstOrNull { it.isClickable } ?: nodes.firstOrNull()
            if (searchNode != null) break
        }
        if (searchNode != null) {
            var n: AccessibilityNodeInfo? = searchNode
            while (n != null && !n.isClickable) n = n.parent
            n?.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        }
        handler.postDelayed({
            val r = rootInActiveWindow
            val edit = findEditable(r)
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
