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

class FloatingMarketOverlay(
    private val service: AccessibilityService,
    private val onQuickJump: (String) -> Unit,
    private val currentStock: () -> Pair<String, String>?
) {
    private val wm = service.getSystemService(WindowManager::class.java)
    private var bubble: View? = null
    private var panel: View? = null
    private var snapshot: LadderSnapshot? = null
    private var sentiment: MarketSentimentSnapshot? = null
    private val refreshHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private var expanded = false
    private var renderingSentiment = false
    private val periodicRefresh = object : Runnable {
        override fun run() {
            if (!expanded) return
            loadMarketSentiment()
            refreshHandler.postDelayed(this, 30_000L)
        }
    }

    private fun dp(v: Int) = (v * service.resources.displayMetrics.density).toInt()

    fun attach() {
        if (bubble != null) return
        val button = TextView(service).apply {
            text = "情报"
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            background = GradientDrawable().apply {
                setColor(Color.rgb(30, 105, 190))
                cornerRadius = dp(28).toFloat()
                setStroke(dp(1), Color.WHITE)
            }
            setOnClickListener { if (expanded) dismissPanel() else openPanel() }
        }
        val params = WindowManager.LayoutParams(
            dp(52), dp(52), WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            android.graphics.PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.RIGHT or Gravity.CENTER_VERTICAL; x = dp(8) }
        try {
            wm.addView(button, params)
            bubble = button
        } catch (_: Exception) { }
    }

    fun update(snapshot: LadderSnapshot?) {
        this.snapshot = snapshot
        if (expanded) openPanel()
    }

    private fun openPanel() {
        dismissPanel()
        expanded = true
        val root = LinearLayout(service).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = GradientDrawable().apply {
                setColor(Color.rgb(22, 29, 40))
                cornerRadius = dp(14).toFloat()
                setStroke(dp(1), Color.rgb(80, 100, 125))
            }
        }
        val header = LinearLayout(service).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        header.addView(TextView(service).apply {
            text = "板块情报 · 前排优先"
            textSize = 17f; typeface = Typeface.DEFAULT_BOLD; setTextColor(Color.WHITE)
        }, LinearLayout.LayoutParams(0, dp(38), 1f))
        header.addView(Button(service).apply {
            text = "收起"; setOnClickListener { dismissPanel() }
        })
        root.addView(header)

        val stock = currentStock()
        root.addView(TextView(service).apply {
            text = if (stock != null) "当前股票：${stock.first}（${stock.second}）" else "当前股票：暂未识别（可从同花顺分时/K线标题读取）"
            textSize = 12f; setTextColor(Color.LTGRAY)
        })
        val actions = LinearLayout(service).apply { orientation = LinearLayout.HORIZONTAL }
        actions.addView(Button(service).apply {
            text = "快跳当前股"
            isEnabled = stock != null
            setOnClickListener { stock?.let { onQuickJump(it.second) } }
        }, LinearLayout.LayoutParams(0, dp(42), 1f))
        actions.addView(Button(service).apply {
            text = "刷新昨日梯队"
            setOnClickListener { loadData() }
        }, LinearLayout.LayoutParams(0, dp(42), 1f))
        root.addView(actions)

        val market = sentiment
        root.addView(TextView(service).apply {
            text = "市场情绪 · ${market?.dateLabel ?: "正在获取"}"
            textSize = 16f; typeface = Typeface.DEFAULT_BOLD; setTextColor(Color.WHITE)
            setPadding(0, dp(10), 0, dp(5))
        })
        val emotionText = if (market == null) {
            "市场数据读取中……"
        } else {
            val up = market.advancing?.toString() ?: "—"
            val down = market.declining?.toString() ?: "—"
            val flat = market.unchanged?.toString() ?: "—"
            val turnover = market.totalAmountYi?.let { String.format(java.util.Locale.CHINA, "%.0f亿", it) } ?: "—"
            val zt = market.limitUps?.toString() ?: "—"
            val dt = market.limitDowns?.toString() ?: "—"
            val zb = market.brokenBoards?.toString() ?: "—"
            val height = market.maxBoards?.let { "${it}板" } ?: "—"
            val rate = market.sealRate?.let { String.format(java.util.Locale.CHINA, "%.1f%%", it) } ?: "—"
            "上涨 $up    下跌 $down    平盘 $flat\n成交额 $turnover\n涨停 $zt    跌停 $dt    炸板 $zb\n封板率 $rate    最高连板 $height"
        }
        root.addView(TextView(service).apply {
            text = emotionText
            textSize = 13f; setTextColor(Color.rgb(225, 232, 240))
            setPadding(dp(8), dp(8), dp(8), dp(8))
            background = GradientDrawable().apply {
                setColor(Color.rgb(35, 47, 62)); cornerRadius = dp(8).toFloat()
            }
        })
        if (market?.warnings?.isNotEmpty() == true) root.addView(TextView(service).apply {
            text = "数据提示：" + market.warnings.joinToString("、")
            textSize = 10f; setTextColor(Color.rgb(255, 180, 120)); setPadding(0, dp(3), 0, dp(4))
        })
        if (market != null) {
            val firstBoard = market.limitUpStocks.count { it.boards <= 1 }
            val secondBoard = market.limitUpStocks.count { it.boards == 2 }
            val highBoard = market.limitUpStocks.count { it.boards >= 3 }
            root.addView(TextView(service).apply {
                text = "连板梯队：首板 $firstBoard 只 · 二板 $secondBoard 只 · 三板及以上 $highBoard 只"
                textSize = 12f; setTextColor(Color.rgb(225, 232, 240)); setPadding(0, dp(4), 0, dp(5))
            })
            root.addView(TextView(service).apply {
                text = "板块涨停梯队（按东方财富行业归类）"
                textSize = 14f; typeface = Typeface.DEFAULT_BOLD; setTextColor(Color.WHITE)
                setPadding(0, dp(8), 0, dp(4))
            })
            market.sectors.take(8).forEach { sector ->
                root.addView(TextView(service).apply {
                    val leaders = sector.stocks.take(4).joinToString("、") {
                        it.name + if (it.boards > 1) "${it.boards}板" else "首板"
                    }
                    text = "${sector.name}  涨停${sector.limitUps}只\n$leaders"
                    textSize = 12f; setTextColor(Color.rgb(255, 211, 120))
                    setPadding(dp(8), dp(5), dp(8), dp(5))
                })
            }
            if (market.brokenStocks.isNotEmpty()) root.addView(TextView(service).apply {
                text = "炸板观察：" + market.brokenStocks.take(12).joinToString("、") { it.name }
                textSize = 11f; setTextColor(Color.rgb(255, 130, 110)); setPadding(0, dp(5), 0, dp(5))
            })
            if (market.limitDownStocks.isNotEmpty()) root.addView(TextView(service).apply {
                text = "跌停名单：" + market.limitDownStocks.take(10).joinToString("、") { it.name }
                textSize = 11f; setTextColor(Color.rgb(255, 130, 110)); setPadding(0, dp(3), 0, dp(5))
            })
        }
        root.addView(TextView(service).apply {
            text = if (market == null) "市场情绪数据尚未加载" else "行情更新时间：${market.updatedAt} · ${market.source}"
            textSize = 10f; setTextColor(Color.GRAY); setPadding(0, dp(3), 0, dp(6))
        })

        val data = snapshot
        root.addView(TextView(service).apply {
            text = if (data == null) "正在读取乐咕乐股连板天梯…" else "数据日期：${data.dateLabel} · 更新 ${data.updatedAt}\\n按昨日收盘梯队排序；盘中异动需实时行情源支持。"
            textSize = 11f; setTextColor(Color.LTGRAY); setPadding(0, dp(4), 0, dp(8))
        })

        val scroll = ScrollView(service)
        val body = LinearLayout(service).apply { orientation = LinearLayout.VERTICAL }
        if (data == null) {
            body.addView(TextView(service).apply {
                text = "数据尚未加载成功。请检查网络，稍后点“刷新昨日梯队”。"
                textSize = 13f; setTextColor(Color.WHITE); setPadding(0, dp(12), 0, dp(12))
            })
        } else {
            data.sectors.take(12).forEach { sector ->
                val section = LinearLayout(service).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(0, dp(8), 0, dp(8))
                }
                section.addView(TextView(service).apply {
                    text = "${sector.name}  ·  涨停${sector.sealed} / 炸板及冲击失败${sector.broken}  ·  涨${sector.advancing ?: "-"} 跌${sector.declining ?: "-"}"
                    textSize = 13f; typeface = Typeface.DEFAULT_BOLD; setTextColor(Color.rgb(255, 211, 120))
                })
                val leaders = sector.stocks.sortedWith(compareByDescending<LadderStock> { it.boards }.thenBy { it.sourceOrder }).take(4)
                section.addView(TextView(service).apply {
                    text = "前排监控：" + leaders.joinToString("  ") { "${it.name} ${if (it.boards > 0) it.boards.toString() + "板" else "断板"}" }
                    textSize = 12f; setTextColor(Color.WHITE)
                })
                val frontCodes = leaders.map { it.code }.toSet()
                val middle = sector.stocks.filter { it.code !in frontCodes && it.marketCapYi != null }
                    .maxByOrNull { it.marketCapYi ?: 0.0 }
                section.addView(TextView(service).apply {
                    text = if (middle != null) "中军观察：${middle.name}（总市值约${middle.marketCapYi}亿）" else "中军观察：暂无可识别市值数据"
                    textSize = 11f; setTextColor(Color.LTGRAY)
                })
                val warning = sector.stocks.filter { it.status == "炸板" || it.status == "冲击失败" }
                if (warning.isNotEmpty()) section.addView(TextView(service).apply {
                    text = "分歧名单：" + warning.take(4).joinToString("、") { it.name + "（" + it.status + "）" }
                    textSize = 11f; setTextColor(Color.rgb(255, 130, 110))
                })
                body.addView(section)
                body.addView(View(service).apply { setBackgroundColor(Color.rgb(60, 72, 88)) },
                    LinearLayout.LayoutParams(-1, dp(1)))
            }
        }
        scroll.addView(body)
        root.addView(scroll, LinearLayout.LayoutParams(-1, dp(390)))
        root.addView(TextView(service).apply {
            text = "来源：乐咕乐股连板天梯 · 收盘数据不是实时盘口，不据此伪报漏单/实时炸板"
            textSize = 10f; setTextColor(Color.GRAY); setPadding(0, dp(6), 0, 0)
        })

        val params = WindowManager.LayoutParams(
            minOf(service.resources.displayMetrics.widthPixels - dp(20), dp(390)),
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            android.graphics.PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL; y = dp(72) }
        try {
            wm.addView(root, params)
            panel = root
        } catch (_: Exception) { expanded = false }
        if (data == null) loadData()
        loadMarketSentiment()
        refreshHandler.removeCallbacks(periodicRefresh)
        refreshHandler.postDelayed(periodicRefresh, 30_000L)
    }

    private fun loadMarketSentiment() {
        if (renderingSentiment) return
        MarketSentimentRepository.load { result ->
            sentiment = result
            if (expanded) {
                renderingSentiment = true
                openPanel()
                renderingSentiment = false
            }
        }
    }

    private fun loadData() {
        LadderDataRepository.load { result ->
            snapshot = result
            if (expanded) openPanel()
        }
    }

    private fun dismissPanel() {
        refreshHandler.removeCallbacks(periodicRefresh)
        panel?.let { try { wm.removeView(it) } catch (_: Exception) {} }
        panel = null
        expanded = false
    }

    fun dismiss() {
        dismissPanel()
        bubble?.let { try { wm.removeView(it) } catch (_: Exception) {} }
        bubble = null
    }
}
