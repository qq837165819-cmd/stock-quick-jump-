package com.stockquickjump

import android.accessibilityservice.AccessibilityService
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

class ConceptOverlay(private val service: AccessibilityService) {
    private val wm = service.getSystemService(WindowManager::class.java)
    private var panel: View? = null

    fun show(result: StockConceptResult) {
        dismiss()
        val density = service.resources.displayMetrics.density
        fun dp(value: Int) = (value * density).toInt()
        val root = LinearLayout(service).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(10))
            background = GradientDrawable().apply {
                setColor(Color.rgb(25, 31, 42))
                cornerRadius = dp(14).toFloat()
                setStroke(dp(1), Color.rgb(75, 91, 112))
            }
        }
        val top = LinearLayout(service).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        top.addView(TextView(service).apply {
            text = "${result.stockName}  ${result.code}"
            setTextColor(Color.WHITE); textSize = 17f; typeface = Typeface.DEFAULT_BOLD
        }, LinearLayout.LayoutParams(0, dp(32), 1f))
        top.addView(Button(service).apply {
            text = "×"; textSize = 18f; setTextColor(Color.WHITE)
            setBackgroundColor(Color.TRANSPARENT)
            setOnClickListener { dismiss() }
        }, LinearLayout.LayoutParams(dp(42), dp(38)))
        root.addView(top)

        val scroll = ScrollView(service)
        val body = LinearLayout(service).apply { orientation = LinearLayout.VERTICAL }
        body.addView(TextView(service).apply {
            text = "看盘吧 · ${result.dateLabel} · 更新 ${result.updatedAt}"
            setTextColor(Color.LTGRAY); textSize = 11f
        })
        if (result.concepts.isEmpty()) {
            body.addView(TextView(service).apply {
                text = "已识别股票，但暂时没有匹配到看盘吧概念数据。可能是网页结构变化或当日暂无对应记录。"
                setTextColor(Color.LTGRAY); textSize = 13f
                setPadding(0, dp(14), 0, dp(14))
            })
        }
        result.concepts.forEachIndexed { index, stat ->
            val section = LinearLayout(service).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, dp(10), 0, dp(6))
            }
            section.addView(TextView(service).apply {
                text = "${stat.name}  ·  涨停排名第${stat.rank}"
                setTextColor(Color.rgb(255, 210, 110)); textSize = 15f; typeface = Typeface.DEFAULT_BOLD
            })
            val metrics = LinearLayout(service).apply { orientation = LinearLayout.HORIZONTAL }
            fun metric(value: String, label: String, color: Int) = TextView(service).apply {
                text = "$value\n$label"; textSize = 14f; gravity = Gravity.CENTER
                setTextColor(color); setPadding(dp(5), dp(8), dp(5), dp(8))
            }
            metrics.addView(metric(stat.sealed.toString(), "涨停", Color.rgb(255, 100, 100)), LinearLayout.LayoutParams(0, dp(54), 1f))
            metrics.addView(metric(stat.broken.toString(), "炸板", Color.rgb(80, 190, 140)), LinearLayout.LayoutParams(0, dp(54), 1f))
            metrics.addView(metric(if (stat.maxBoard > 0) "${stat.maxBoard}板" else "-", "最高连板", Color.WHITE), LinearLayout.LayoutParams(0, dp(54), 1f))
            section.addView(metrics)
            val ladder = stat.ladder.toSortedMap(compareByDescending { it }).entries.joinToString("   ") {
                "${it.key}板 ${it.value}只"
            }.ifBlank { "暂无封板连板梯队" }
            section.addView(TextView(service).apply {
                text = "连板梯队：$ladder"
                setTextColor(Color.LTGRAY); textSize = 12f
            })
            if (index < result.concepts.lastIndex) {
                section.addView(View(service).apply { setBackgroundColor(Color.rgb(65, 75, 90)) },
                    LinearLayout.LayoutParams(-1, dp(1)))
            }
            body.addView(section)
        }
        scroll.addView(body)
        root.addView(scroll, LinearLayout.LayoutParams(-1, dp(230)))
        root.addView(TextView(service).apply {
            text = "数据来自看盘吧；概念归属及封板状态以网页为准"
            setTextColor(Color.GRAY); textSize = 10f
        })
        val params = WindowManager.LayoutParams(
            minOf(service.resources.displayMetrics.widthPixels - dp(24), dp(380)),
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            android.graphics.PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL; y = dp(74) }
        panel = root
        try { wm.addView(root, params) } catch (_: Exception) { panel = null }
    }

    fun showLookupFailed(stockName: String, code: String) {
        show(StockConceptResult(stockName, code, "暂未获取到概念数据", emptyList(), "--"))
    }

    fun dismiss() {
        panel?.let { try { wm.removeView(it) } catch (_: Exception) {} }
        panel = null
    }
}
