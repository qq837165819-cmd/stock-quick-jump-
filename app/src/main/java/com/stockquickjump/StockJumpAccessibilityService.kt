package com.stockquickjump

import android.accessibilityservice.AccessibilityService
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Bundle

class StockJumpAccessibilityService : AccessibilityService() {
    private val handler = Handler(Looper.getMainLooper())
    private var attempted = false
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event?.packageName?.toString() != "com.hexin.plat.android") return
        val prefs = getSharedPreferences("jump", MODE_PRIVATE)
        val code = prefs.getString("pending_code", null) ?: return
        if (attempted) return
        attempted = true
        handler.postDelayed({ runSearch(code) }, 900)
    }
    private fun runSearch(code: String) {
        val root = rootInActiveWindow ?: run { attempted=false; return }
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
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("stock code", code))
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
        val root = rootInActiveWindow ?: return
        val nodes = root.findAccessibilityNodeInfosByText(code)
        nodes.firstOrNull { it.isClickable }?.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        getSharedPreferences("jump", MODE_PRIVATE).edit().remove("pending_code").apply()
        attempted = false
    }
    override fun onInterrupt() { attempted = false }
}
