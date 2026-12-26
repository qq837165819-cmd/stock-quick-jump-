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
    private var mode: PanelMode = PanelMode.CLOSED
    private var rendering = false

    private enum class PanelMode { CLOSED, MENU, MARKET, SELL }

    private val periodicRefresh = object : Runnable {
        override fun run() {
            if (mode != PanelMode.MARKET) return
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
            setOnClickListener { if (mode == PanelMode.CLOSED) openMenu() else closePanel() }
        }
        val params = WindowManager.LayoutParams(
            dp(52), dp(52), WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            android.graphics.PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.RIGHT or Gravity.CENTER_VERTICAL; x = dp(8) }
        try { wm.addView(button, params); bubble = button } catch (_: Exception) { }
    }

    fun update(snapshot: LadderSnapshot?) {
        this.snapshot = snapshot
        if (mode == PanelMode.SELL) renderSellPanel()
    }

    private fun basePanel(title: String): LinearLayout {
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
            text = title; textSize = 16f; typeface = Typeface.DEFAULT_BOLD; setTextColor(Color.WHITE)
        }, LinearLayout.LayoutParams(0, dp(40), 1f))
        header.addView(Button(service).apply { text = "返回"; setOnClickListener { openMenu() } })
        header.addView(Button(service).apply { text = "关闭"; setOnClickListener { closePanel() } })
        root.addView(header)
        return root
    }

    private fun openMenu() {
        closePanel()
        mode = PanelMode.MENU
        val root = basePanel("股票情报")
        root.addView(TextView(service).apply {
            text = "请选择要查看的内容，两类信息独立显示。"
            textSize = 12f; setTextColor(Color.LTGRAY); setPadding(0, 0, 0, dp(8))
        })
        root.addView(Button(service).apply {
            text = "市场情绪"
            setOnClickListener { openMarketPanel() }
        }, LinearLayout.LayoutParams(-1, dp(48)))
        root.addView(Button(service).apply {
            text = "卖出预警"
            setOnClickListener { openSellPanel() }
        }, LinearLayout.LayoutParams(-1, dp(48)))
        showPanel(root, dp(190))
    }

    private fun openMarketPanel() {
        closePanel()
        mode = PanelMode.MARKET
        renderMarketPanel()
        if (sentiment == null) loadMarketSentiment()
        refreshHandler.removeCallbacks(periodicRefresh)
        refreshHandler.postDelayed(periodicRefresh, 30_000L)
    }

    private fun renderMarketPanel() {
        if (mode != PanelMode.MARKET || rendering) return
        removePanelView()
        rendering = true
        val root = basePanel("市场情绪 · 全市场")
        val market = sentiment
        val text = if (market == null) "市场数据读取中……" else {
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
            text = text; textSize = 13f; setTextColor(Color.rgb(225, 232, 240))
            setPadding(dp(8), dp(8), dp(8), dp(8))
            background = GradientDrawable().apply { setColor(Color.rgb(35, 47, 62)); cornerRadius = dp(8).toFloat() }
        })
        if (market?.warnings?.isNotEmpty() == true) root.addView(TextView(service).apply {
            text = "数据提示：" + market.warnings.joinToString("、")
            textSize = 10f; setTextColor(Color.rgb(255, 180, 120)); setPadding(0, dp(3), 0, dp(4))
        })
        if (market != null) {
            val first = market.limitUpStocks.count { it.boards <= 1 }
            val second = market.limitUpStocks.count { it.boards == 2 }
            val high = market.limitUpStocks.count { it.boards >= 3 }
            root.addView(TextView(service).apply {
                text = "连板梯队：首板 $first 只 · 二板 $second 只 · 三板及以上 $high 只"
                textSize = 12f; setTextColor(Color.WHITE); setPadding(0, dp(5), 0, dp(5))
            })
            root.addView(TextView(service).apply {
                text = "行业涨停分布（非个股持仓信息）"
                textSize = 14f; typeface = Typeface.DEFAULT_BOLD; setTextColor(Color.WHITE)
                setPadding(0, dp(6), 0, dp(4))
            })
            market.sectors.take(10).forEach { sector ->
                root.addView(TextView(service).apply {
                    val leaders = sector.stocks.take(5).joinToString("、") {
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
            text = if (market == null) "数据尚未加载" else "${market.dateLabel} · 更新 ${market.updatedAt} · ${market.source}"
            textSize = 10f; setTextColor(Color.GRAY); setPadding(0, dp(5), 0, 0)
        })
        showScrollable(root, dp(500))
        rendering = false
    }

    private fun openSellPanel() {
        closePanel()
        mode = PanelMode.SELL
        renderSellPanel()
        if (snapshot == null) loadData()
    }

    private fun renderSellPanel() {
        if (mode != PanelMode.SELL || rendering) return
        removePanelView()
        rendering = true
        val root = basePanel("卖出预警 · 当前股票")
        val stock = currentStock()
        if (stock == null) {
            root.addView(TextView(service).apply {
                text = "暂未识别当前股票。请先切换到同花顺个股分时或日K界面，再打开卖出预警。"
                textSize = 13f; setTextColor(Color.WHITE); setPadding(0, dp(12), 0, dp(12))
            })
        } else {
            root.addView(TextView(service).apply {
                text = "${stock.first}（${stock.second}）"
                textSize = 18f; typeface = Typeface.DEFAULT_BOLD; setTextColor(Color.WHITE)
                setPadding(0, dp(6), 0, dp(8))
            })
            root.addView(Button(service).apply {
                text = "快跳当前股"
                setOnClickListener { onQuickJump(stock.second) }
            }, LinearLayout.LayoutParams(-1, dp(42)))

            val data = snapshot
            val matched = data?.sectors?.firstOrNull { sector -> sector.stocks.any { it.code == stock.second } }
            if (matched == null) {
                root.addView(TextView(service).apply {
                    text = "板块关联：暂未从昨日梯队中匹配到该股票。"
                    textSize = 12f; setTextColor(Color.LTGRAY); setPadding(0, dp(8), 0, dp(5))
                })
            } else {
                val item = matched.stocks.first { it.code == stock.second }
                root.addView(TextView(service).apply {
                    text = "所属梯队：${matched.name}\n昨日梯队：${if (item.boards > 0) item.boards.toString() + "板" else "首板"} · 状态：${item.status}"
                    textSize = 13f; setTextColor(Color.rgb(255, 211, 120)); setPadding(0, dp(8), 0, dp(5))
                })
                val leaders = matched.stocks.sortedWith(compareByDescending<LadderStock> { it.boards }.thenBy { it.sourceOrder }).take(4)
                root.addView(TextView(service).apply {
                    text = "板块前排：" + leaders.joinToString("、") { "${it.name} ${if (it.boards > 0) it.boards.toString() + "板" else "首板"}" }
                    textSize = 12f; setTextColor(Color.WHITE); setPadding(0, dp(5), 0, dp(5))
                })
                val frontCodes = leaders.map { it.code }.toSet()
                val middle = matched.stocks.filter { it.code !in frontCodes && it.marketCapYi != null }
                    .maxByOrNull { it.marketCapYi ?: 0.0 }
                root.addView(TextView(service).apply {
                    text = if (middle != null) "中军观察候选：${middle.name}" else "中军观察候选：暂无可识别数据"
                    textSize = 12f; setTextColor(Color.LTGRAY); setPadding(0, dp(4), 0, dp(5))
                })
            }
        }
        root.addView(TextView(service).apply {
            text = "预警状态：当前版本尚未接入实时盘口/逐笔数据，因此不生成封单骤减、炸板或卖出信号。上述内容仅作昨日梯队与板块关联参考。"
            textSize = 11f; setTextColor(Color.rgb(255, 180, 120)); setPadding(0, dp(10), 0, dp(4))
        })
        showPanel(root, dp(390))
        rendering = false
    }

    private fun showScrollable(root: LinearLayout, maxHeight: Int) {
        val scroll = ScrollView(service)
        val content = LinearLayout(service).apply { orientation = LinearLayout.VERTICAL }
        while (root.childCount > 1) {
            val child = root.getChildAt(1)
            root.removeViewAt(1)
            content.addView(child)
        }
        scroll.addView(content)
        root.addView(scroll, LinearLayout.LayoutParams(-1, maxHeight))
        showPanel(root, maxHeight + dp(58))
    }

    private fun showPanel(root: View, requestedHeight: Int) {
        val params = WindowManager.LayoutParams(
            minOf(service.resources.displayMetrics.widthPixels - dp(20), dp(390)),
            minOf(requestedHeight, (service.resources.displayMetrics.heightPixels * 0.72f).toInt()),
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            android.graphics.PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL; y = dp(72) }
        try { wm.addView(root, params); panel = root } catch (_: Exception) { mode = PanelMode.CLOSED }
    }

    private fun loadMarketSentiment() {
        if (mode != PanelMode.MARKET || rendering) return
        MarketSentimentRepository.load { result ->
            sentiment = result
            if (mode == PanelMode.MARKET) renderMarketPanel()
        }
    }

    private fun loadData() {
        LadderDataRepository.load { result ->
            snapshot = result
            if (mode == PanelMode.SELL) renderSellPanel()
        }
    }

    private fun removePanelView() {
        panel?.let { try { wm.removeView(it) } catch (_: Exception) { } }
        panel = null
    }

    private fun closePanel() {
        refreshHandler.removeCallbacks(periodicRefresh)
        removePanelView()
        mode = PanelMode.CLOSED
    }

    fun dismiss() {
        closePanel()
        bubble?.let { try { wm.removeView(it) } catch (_: Exception) { } }
        bubble = null
    }
}
