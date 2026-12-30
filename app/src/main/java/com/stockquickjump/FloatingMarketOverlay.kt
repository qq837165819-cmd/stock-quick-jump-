package com.stockquickjump

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.IntentFilter
import android.os.Build
import android.net.Uri
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

class FloatingMarketOverlay(
    private val service: AccessibilityService,
    private val onQuickJump: (String) -> Unit,
    private val currentStock: () -> Pair<String, String>?,
    private val onReturnToSource: () -> Unit
) {
    private val wm = service.getSystemService(WindowManager::class.java)
    private var bubble: View? = null
    private var screenReceiverRegistered = false
    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> bubble?.visibility = View.GONE
                Intent.ACTION_SCREEN_ON -> bubble?.visibility = View.VISIBLE
            }
        }
    }
    private var bubbleParams: WindowManager.LayoutParams? = null
    private var panel: View? = null
    private var panelLayoutParams: WindowManager.LayoutParams? = null
    private var panelX = dp(8)
    private var panelY = -1
    private var rememberedPanelHeight = 0
    private var rememberedScrollY = 0
    private var lastUserInteractionAt = 0L

    private fun markPanelInteraction() { lastUserInteractionAt = System.currentTimeMillis() }
    private fun shouldDeferPanelRedraw(): Boolean = System.currentTimeMillis() - lastUserInteractionAt < 2200L
    private var snapshot: LadderSnapshot? = null
    private var yesterdayPerformance: YesterdayPerformanceSnapshot? = null
    private var sellSectorMembership: StockSectorMembership? = null
    private var sellSectorRequestedCode: String? = null
    private var sellSectorLoadingCode: String? = null
    private var performanceLoading = false
    private var sentiment: MarketSentimentSnapshot? = null
    private val refreshHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private var mode: PanelMode = PanelMode.CLOSED
    private var rendering = false
    private var returnButton: View? = null

    private enum class PanelMode { CLOSED, MENU, MARKET, BUY, SELL }

    private val periodicRefresh = object : Runnable {
        override fun run() {
            if (mode !in listOf(PanelMode.MARKET, PanelMode.BUY, PanelMode.SELL)) return
            loadMarketSentiment()
            loadData()
            if (mode == PanelMode.SELL || mode == PanelMode.MARKET) loadYesterdayPerformance()
            refreshHandler.postDelayed(this, 10_000L)
        }
    }

    private fun dp(v: Int) = (v * service.resources.displayMetrics.density).toInt()

    private fun boardLabel(stock: LadderStock): String {
        val exact = Regex("(?:\\d+天)?\\d+板").find(stock.detail)?.value
        return exact ?: when {
            stock.boards > 1 -> "${stock.boards}板"
            stock.boards == 1 -> "首板"
            else -> "板数待确认"
        }
    }

    private fun stockReason(code: String): String {
        val detail = snapshot?.allStocks?.firstOrNull { it.code == code }?.detail ?: return "涨停原因：暂无公开归因"
        val codeIndex = detail.indexOf(code)
        var reason = if (codeIndex >= 0) detail.substring(codeIndex + code.length) else detail
        reason = reason.replace(Regex("^(?:\\s*(?:\\d+天)?\\d+板|\\s*首板)?\\s*\\d{1,2}:\\d{2}\\s*(?:封板|炸板|观察)?\\s*"), "")
            .replace(Regex("\\s+"), " ")
            .trim()
        reason = reason.replace(Regex("^(?:封板|炸板|观察)\\s*"), "").trim()
        return if (reason.isBlank() || reason == detail) "涨停原因：暂无公开归因" else "涨停原因：$reason"
    }

    private fun addClickableStock(
        root: LinearLayout,
        name: String,
        code: String,
        note: String = "",
        showReason: Boolean = true,
        highlight: Boolean = false
    ) {
        val row = LinearLayout(service).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(5), dp(8), dp(5))
            background = GradientDrawable().apply {
                setColor(Color.rgb(35, 47, 62))
                cornerRadius = dp(7).toFloat()
            }
            setOnClickListener { onQuickJump(code) }
        }
        row.addView(TextView(service).apply {
            text = if (note.isBlank()) name else "$name  $note"
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            val pct = Regex("[+-]\\d+(?:\\.\\d+)?%").find(note)?.value
            val titleColor = when {
                pct?.startsWith("+") == true -> Color.rgb(255, 82, 92)
                pct?.startsWith("-") == true || note.contains("跌停") -> Color.rgb(75, 210, 135)
                highlight -> Color.rgb(255, 88, 96)
                else -> Color.WHITE
            }
            setTextColor(titleColor)
            maxLines = 1
        })
        if (showReason) row.addView(TextView(service).apply {
            text = stockReason(code)
            textSize = 10f
            setTextColor(Color.rgb(190, 205, 220))
            setPadding(0, dp(2), 0, 0)
            maxLines = 2
        })
        root.addView(row, LinearLayout.LayoutParams(-1, -2).apply {
            topMargin = dp(3)
        })
    }

    fun attach() {
        if (bubble != null) return
        if (!screenReceiverRegistered) {
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_SCREEN_ON)
            }
            if (Build.VERSION.SDK_INT >= 33) {
                service.registerReceiver(screenReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                @Suppress("DEPRECATION")
                service.registerReceiver(screenReceiver, filter)
            }
            screenReceiverRegistered = true
        }
        val bar = LinearLayout(service).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(0, dp(4), 0, dp(4))
            alpha = 1f
            visibility = if (service.getSystemService(android.os.PowerManager::class.java).isInteractive) View.VISIBLE else View.GONE
            setBackgroundColor(Color.TRANSPARENT)
            elevation = 0f
        }
        val previousX = bubbleParams?.x
        val previousY = bubbleParams?.y
        val params = WindowManager.LayoutParams(
            dp(42), dp(166), WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            android.graphics.PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.RIGHT or Gravity.TOP
            x = previousX ?: dp(4)
            y = previousY ?: (service.resources.displayMetrics.heightPixels - dp(166)) / 2
        }
        bubbleParams = params
        fun addSideButton(label: String, color: Int, action: () -> Unit) {
            val button = TextView(service).apply {
                text = label
                textSize = 13f
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                setTextColor(Color.WHITE)
                // The three primary controls are more translucent; keep the temporary return control unchanged.
                alpha = if (label == "返") 0.90f else 0.78f
                elevation = 0f
                stateListAnimator = null
                background = GradientDrawable().apply {
                    val backgroundAlpha = if (label == "返") 205 else 155
                    setColor(Color.argb(backgroundAlpha, Color.red(color), Color.green(color), Color.blue(color)))
                    cornerRadius = dp(14).toFloat()
                }
                var downX = 0f
                var downY = 0f
                var startX = 0
                var startY = 0
                var moved = false
                setOnTouchListener { _, event ->
                    when (event.actionMasked) {
                        MotionEvent.ACTION_DOWN -> {
                            downX = event.rawX
                            downY = event.rawY
                            startX = params.x
                            startY = params.y
                            moved = false
                            true
                        }
                        MotionEvent.ACTION_MOVE -> {
                            val dx = event.rawX - downX
                            val dy = event.rawY - downY
                            if (kotlin.math.abs(dx) > dp(5) || kotlin.math.abs(dy) > dp(5)) moved = true
                            if (moved) {
                                params.x = (startX - dx.toInt()).coerceIn(0,
                                    service.resources.displayMetrics.widthPixels - dp(42))
                                params.y = (startY + dy.toInt()).coerceIn(0,
                                    service.resources.displayMetrics.heightPixels - dp(166))
                                try { wm.updateViewLayout(bar, params) } catch (_: Exception) { }
                            }
                            true
                        }
                        MotionEvent.ACTION_UP -> {
                            if (!moved) action()
                            true
                        }
                        MotionEvent.ACTION_CANCEL -> true
                        else -> true
                    }
                }
            }
            val lp = LinearLayout.LayoutParams(dp(34), dp(34))
            if (bar.childCount > 0) lp.topMargin = dp(4)
            bar.addView(button, lp)
            if (label == "返") returnButton = button
        }
        addSideButton("市", Color.rgb(30, 105, 190)) { openMarketPanel() }
        addSideButton("买", Color.rgb(38, 145, 105)) { openBuyPanel() }
        addSideButton("卖", Color.rgb(190, 75, 65)) { openSellPanel() }
        addSideButton("返", Color.rgb(105, 105, 125)) { onReturnToSource() }
        returnButton?.visibility = View.GONE
        try { wm.addView(bar, params); bubble = bar } catch (_: Exception) { }
    }

    private fun openExternalPage(url: String) {
        closePanel()
        try {
            service.startActivity(
                Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        } catch (_: Exception) {
            // Keep the floating controls available if no browser can handle the URL.
        }
    }

    fun setReturnVisible(visible: Boolean) {
        returnButton?.visibility = if (visible) View.VISIBLE else View.GONE
    }

    fun closeForStockJump() {
        closePanel()
    }

    fun update(snapshot: LadderSnapshot?) {
        this.snapshot = snapshot
        if (mode == PanelMode.BUY) renderBuyPanel() else if (mode == PanelMode.SELL) renderSellPanel()
    }

    private fun basePanel(title: String, showBack: Boolean = true): LinearLayout {
        val root = LinearLayout(service).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = GradientDrawable().apply {
                setColors(intArrayOf(Color.rgb(39, 51, 68), Color.rgb(19, 26, 38)))
                orientation = GradientDrawable.Orientation.TL_BR
                cornerRadius = dp(14).toFloat()
                setStroke(dp(1), Color.rgb(92, 116, 145))
            }
            elevation = dp(10).toFloat()
            clipToOutline = true
        }
        val header = LinearLayout(service).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val dragTitle = TextView(service).apply {
            text = title; textSize = 16f; typeface = Typeface.DEFAULT_BOLD; setTextColor(Color.WHITE)
            gravity = Gravity.CENTER_VERTICAL
            var downX = 0f
            var downY = 0f
            var startX = 0
            var startY = 0
            setOnTouchListener { _, event ->
                markPanelInteraction()
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> { downX = event.rawX; downY = event.rawY; startX = panelX; startY = panelY; true }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = (event.rawX - downX).toInt()
                        val dy = (event.rawY - downY).toInt()
                        val lp = panelLayoutParams
                        val maxX = (service.resources.displayMetrics.widthPixels - (lp?.width ?: dp(300))).coerceAtLeast(0)
                        val maxY = (service.resources.displayMetrics.heightPixels - (lp?.height ?: dp(180))).coerceAtLeast(0)
                        panelX = (startX + dx).coerceIn(0, maxX)
                        panelY = (startY + dy).coerceIn(0, maxY)
                        if (lp != null) { lp.x = panelX; lp.y = panelY; panel?.let { v -> try { wm.updateViewLayout(v, lp) } catch (_: Exception) { } } }
                        true
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> true
                    else -> true
                }
            }
        }
        header.addView(dragTitle, LinearLayout.LayoutParams(0, dp(40), 1f))
        if (showBack) header.addView(Button(service).apply { text = "返回"; setOnClickListener { openMenu() } })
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
        if (snapshot == null) loadData()
        loadYesterdayPerformance()
        refreshHandler.removeCallbacks(periodicRefresh)
        refreshHandler.postDelayed(periodicRefresh, 10_000L)
    }

    private fun renderMarketPanel() {
        if (mode != PanelMode.MARKET || rendering || shouldDeferPanelRedraw()) return
        removePanelView()
        rendering = true
        val root = basePanel("市场情绪 · 全市场")
        val market = sentiment
        val kanpanba = snapshot
        val summaryText = if (market == null) "市场数据读取中……" else {
            val up = market.advancing?.toString() ?: "—"
            val down = market.declining?.toString() ?: "—"
            val flat = market.unchanged?.toString() ?: "—"
            val turnover = market.totalAmountYi?.let { String.format(java.util.Locale.CHINA, "%.0f亿", it) } ?: "—"
            val averagePrice = market.averagePrice?.let { String.format(java.util.Locale.CHINA, "%.2f元", it) } ?: "—"
            val firstBoardPremium = yesterdayPerformance?.stocks
                ?.filter { it.stock.boards == 1 && it.changePct != null }
                ?.mapNotNull { it.changePct }?.takeIf { it.isNotEmpty() }?.average()
                ?.let { String.format(java.util.Locale.CHINA, "%+.2f%%", it) } ?: "—"
            val ztCount = kanpanba?.allStocks?.count { it.status == "封板" }
            val zbCount = kanpanba?.allStocks?.count { it.status == "炸板" }
            val firstSealed = kanpanba?.allStocks?.count { it.boards == 1 && it.status == "封板" }
            val firstBroken = kanpanba?.allStocks?.count { it.boards == 1 && it.status == "炸板" }
            val firstTotal = (firstSealed ?: 0) + (firstBroken ?: 0)
            val rateValue = if (firstSealed != null && firstTotal > 0) firstSealed * 100.0 / firstTotal else null
            val zt = ztCount?.toString() ?: market.limitUps?.toString() ?: "—"
            val dt = market.limitDowns?.toString() ?: "—"
            val zb = zbCount?.toString() ?: market.brokenBoards?.toString() ?: "—"
            val height = kanpanba?.allStocks?.maxOfOrNull { it.boards }?.takeIf { it > 0 }?.let { "${it}板" }
                ?: market.maxBoards?.let { "${it}板" } ?: "—"
            val rate = rateValue?.let { String.format(java.util.Locale.CHINA, "%.1f%%", it) }
                ?: market.sealRate?.let { String.format(java.util.Locale.CHINA, "%.1f%%", it) } ?: "—"
            "上涨 $up    下跌 $down    平盘 $flat\n成交额 $turnover    平均股价 $averagePrice\n涨停 $zt    跌停 $dt    炸板 $zb\n封板率 $rate    最高连板 $height\n昨日首板溢价 $firstBoardPremium"
        }
        root.addView(TextView(service).apply {
            text = summaryText; textSize = 13f; setTextColor(Color.rgb(225, 232, 240))
            setPadding(dp(8), dp(8), dp(8), dp(8))
            background = GradientDrawable().apply { setColor(Color.rgb(35, 47, 62)); cornerRadius = dp(8).toFloat() }
        })
        if (market?.warnings?.isNotEmpty() == true) root.addView(TextView(service).apply {
            text = "数据提示：" + market.warnings.joinToString("、")
            textSize = 10f; setTextColor(Color.rgb(255, 180, 120)); setPadding(0, dp(3), 0, dp(4))
        })
        if (kanpanba != null) {
            root.addView(TextView(service).apply {
                text = "板块梯队（龙头及首板重点标记）"
                textSize = 14f; typeface = Typeface.DEFAULT_BOLD; setTextColor(Color.WHITE)
                setPadding(0, dp(7), 0, dp(4))
            })
            val visibleSectors = kanpanba.sectors.take(10)
            val visibleSectorNames = visibleSectors.map { it.name }.toSet()
            val ungroupedDowns = market?.limitDownStocks.orEmpty()
                .filter { it.boards >= 2 && it.industry !in visibleSectorNames }
                .sortedWith(compareByDescending<MarketPoolStock> { it.boards }.thenBy { it.name })
            if (ungroupedDowns.isNotEmpty()) {
                root.addView(TextView(service).apply {
                    text = "其他板块 · 连续跌停"
                    textSize = 12f; typeface = Typeface.DEFAULT_BOLD
                    setTextColor(Color.rgb(90, 215, 145)); setPadding(0, dp(5), 0, dp(2))
                })
                ungroupedDowns.forEach { stock ->
                    addClickableStock(root, stock.name, stock.code, "${stock.boards}连跌停")
                }
            }
            visibleSectors.forEach { sector ->
                val downs = market?.limitDownStocks.orEmpty()
                    .filter { it.boards >= 2 && it.industry == sector.name }
                    .sortedWith(compareByDescending<MarketPoolStock> { it.boards }.thenBy { it.name })
                root.addView(TextView(service).apply {
                    text = "${sector.name}  涨停${sector.sealed}只 · 炸板${sector.broken}只" +
                        if (downs.isNotEmpty()) " · 连续跌停${downs.size}只" else ""
                    textSize = 13f; typeface = Typeface.DEFAULT_BOLD
                    setTextColor(Color.rgb(255, 211, 120)); setPadding(0, dp(7), 0, dp(2))
                })
                downs.forEach { stock ->
                    addClickableStock(root, stock.name, stock.code, "${stock.boards}连跌停")
                }
                val leaderCode = sector.stocks.maxByOrNull { it.boards }?.code
                val firstBoardCode = sector.stocks.filter { it.boards == 1 }.minByOrNull { it.sourceOrder }?.code
                sector.stocks.take(8).forEach { stock ->
                    val note = when {
                        stock.status.contains("炸板") -> "炸板"
                        stock.boards > 0 -> boardLabel(stock)
                        else -> stock.status
                    }
                    addClickableStock(root, stock.name, stock.code, note, showReason = false,
                        highlight = stock.code == leaderCode || stock.code == firstBoardCode)
                }
            }
        } else {
            root.addView(TextView(service).apply {
                text = "看盘吧板块数据读取中……"
                textSize = 11f; setTextColor(Color.LTGRAY); setPadding(0, dp(6), 0, dp(6))
            })
        }
        root.addView(TextView(service).apply {
            text = if (market == null) "数据尚未加载" else "${kanpanba?.dateLabel ?: market.dateLabel} · 更新 ${kanpanba?.updatedAt ?: market.updatedAt} · 看盘吧板块 + 东方财富市场行情"
            textSize = 10f; setTextColor(Color.GRAY); setPadding(0, dp(5), 0, 0)
        })
        showScrollable(root, dp(500))
        rendering = false
    }

    private fun openBuyPanel() {
        closePanel()
        mode = PanelMode.BUY
        renderBuyPanel()
        if (snapshot == null) loadData()
        if (sentiment == null) loadMarketSentiment()
        refreshHandler.removeCallbacks(periodicRefresh)
        refreshHandler.postDelayed(periodicRefresh, 10_000L)
    }

    private fun renderBuyPanel() {
        if (mode != PanelMode.BUY || rendering || shouldDeferPanelRedraw()) return
        removePanelView()
        rendering = true
        val root = basePanel("板块情报 · 买入", showBack = false)
        val stock = currentStock()
        if (stock == null) {
            root.addView(TextView(service).apply {
                text = "请先在同花顺打开个股页面，再点击右侧“买”。"
                textSize = 13f; setTextColor(Color.WHITE); setPadding(0, dp(12), 0, dp(12))
            })
        } else {
            root.addView(TextView(service).apply {
                val current = snapshot?.allStocks?.firstOrNull { it.code == stock.second }
                text = if (current == null) stock.first else "${stock.first}  ${boardLabel(current)}"
                textSize = 17f; typeface = Typeface.DEFAULT_BOLD
                setTextColor(if ((current?.boards ?: 0) > 0) Color.rgb(255, 88, 96) else Color.WHITE)
                setPadding(0, dp(5), 0, dp(5))
            })
            val data = snapshot
            val matched = data?.sectors?.firstOrNull { sector -> sector.stocks.any { it.code == stock.second } }
            val rank = data?.sectors?.indexOfFirst { it.name == matched?.name }?.takeIf { it >= 0 }?.plus(1)
            root.addView(TextView(service).apply {
                text = "所属板块：" + (matched?.name ?: "暂未匹配") + "    板块排名：" + (rank?.let { "第 " + it + " 名" } ?: "—")
                textSize = 13f; typeface = Typeface.DEFAULT_BOLD
                setTextColor(Color.rgb(255, 211, 120)); setPadding(0, dp(5), 0, dp(8))
            })
            val summary = LinearLayout(service).apply {
                orientation = LinearLayout.HORIZONTAL
                background = GradientDrawable().apply { setColor(Color.rgb(35, 47, 62)); cornerRadius = dp(8).toFloat() }
                setPadding(dp(8), dp(9), dp(8), dp(9))
            }
            fun addMetric(label: String, value: String, color: Int) {
                val cell = LinearLayout(service).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER }
                cell.addView(TextView(service).apply {
                    text = value; textSize = 20f; typeface = Typeface.DEFAULT_BOLD; setTextColor(color)
                })
                cell.addView(TextView(service).apply { text = label; textSize = 10f; setTextColor(Color.LTGRAY) })
                summary.addView(cell, LinearLayout.LayoutParams(0, -2, 1f))
            }
            addMetric("板块涨停", if (matched == null) "—" else matched.sealed.toString(), Color.rgb(255, 100, 115))
            addMetric("板块炸板", if (matched == null) "—" else matched.broken.toString(), Color.rgb(75, 210, 135))
            root.addView(summary, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
            root.addView(TextView(service).apply {
                text = "板块全部股票（前排优先 · 点击跳转同花顺）"
                textSize = 13f; typeface = Typeface.DEFAULT_BOLD
                setTextColor(Color.WHITE); setPadding(0, dp(5), 0, dp(4))
            })
            // 同一题材内封板与炸板统一展示。
            val members = matched?.stocks.orEmpty().distinctBy { it.code }.sortedWith(
                compareBy<LadderStock> { if (it.status.contains("炸板")) 1 else 0 }
                    .thenByDescending { it.boards }.thenBy { it.sourceOrder }
            )
            val leaderCode = members.maxByOrNull { it.boards }?.code
            val firstBoardCode = members.filter { it.boards == 1 }.minByOrNull { it.sourceOrder }?.code
            if (members.isEmpty()) {
                root.addView(TextView(service).apply {
                    text = if (data == null) "看盘吧数据读取中……" else "看盘吧暂未匹配到该股票所属板块。"
                    textSize = 12f; setTextColor(Color.LTGRAY); setPadding(0, dp(8), 0, dp(8))
                })
            } else {
                members.forEach { member ->
                    val note = when {
                        member.status.contains("炸板") || member.status.contains("冲击失败") -> "炸板"
                        member.boards > 0 -> boardLabel(member)
                        else -> member.status
                    }
                    addClickableStock(root, member.name, member.code, note, showReason = true,
                        highlight = member.code == leaderCode || member.code == firstBoardCode)
                }
            }
            root.addView(TextView(service).apply {
                text = if (data == null) "数据加载中" else data.dateLabel + " · 更新 " + data.updatedAt + " · 看盘吧"
                textSize = 10f; setTextColor(Color.GRAY); setPadding(0, dp(7), 0, 0)
            })
        }
        showScrollable(root, dp(560))
        rendering = false
    }

    private fun openSellPanel() {
        closePanel()
        mode = PanelMode.SELL
        renderSellPanel()
        if (yesterdayPerformance == null && !performanceLoading) loadYesterdayPerformance()
        if (snapshot == null) loadData()
        refreshHandler.removeCallbacks(periodicRefresh)
        refreshHandler.postDelayed(periodicRefresh, 10_000L)
    }

    private fun ensureSellSectorLoaded(code: String, force: Boolean = false) {
        if (!code.matches(Regex("\\d{6}"))) return
        if (!force && sellSectorRequestedCode == code) return
        sellSectorRequestedCode = code
        sellSectorLoadingCode = code
        sellSectorMembership = null
        YesterdayPerformanceRepository.loadStockSectors(code) { result ->
            if (sellSectorRequestedCode != code) return@loadStockSectors
            sellSectorMembership = result
            sellSectorLoadingCode = null
            if (mode == PanelMode.SELL) renderSellPanel()
        }
    }

    private fun renderSellPanel() {
        if (mode != PanelMode.SELL || rendering || shouldDeferPanelRedraw()) return
        val stock = currentStock()
        stock?.let { ensureSellSectorLoaded(it.second) }
        removePanelView()
        rendering = true
        val root = basePanel("所属板块 · 昨日涨停今日表现", showBack = false)
        val performance = yesterdayPerformance
        val ladderSector = stock?.let { selected ->
            snapshot?.sectors?.firstOrNull { sector -> sector.stocks.any { it.code == selected.second } }
        }
        val membership = sellSectorMembership?.takeIf { it.names.isNotEmpty() || it.memberCodes.isNotEmpty() }
        val sectorNames = mutableListOf<String>().apply {
            membership?.names?.forEach { name -> if (name !in this) add(name) }
            ladderSector?.name?.let { if (it !in this) add(it) }
        }
        val memberCodes = membership?.memberCodes.orEmpty()
        val sectorFound = sectorNames.isNotEmpty() || memberCodes.isNotEmpty()
        val sectorTitle = when {
            sectorNames.isNotEmpty() -> sectorNames.take(3).joinToString(" / ") +
                if (sectorNames.size > 3) " 等${sectorNames.size}个板块" else ""
            memberCodes.isNotEmpty() -> "当前股票关联板块"
            else -> "所属板块未识别"
        }
        val allRows = performance?.stocks.orEmpty()
        // 只保留当前股票所属板块的昨日涨停股；识别失败时绝不回退到全市场名单。
        val members = if (!sectorFound) emptyList() else allRows.filter { item ->
            item.stock.code in memberCodes || item.stock.industry in sectorNames
        }
        val validRows = members.filter { it.changePct != null }
        val avg = validRows.takeIf { it.isNotEmpty() }?.mapNotNull { it.changePct }?.average()
        val continued = members.count { it.limitUp }
        val limitDown = members.count { it.limitDown }
        val deepWeak = members.count { it.changePct != null && it.changePct <= -5.0 && !it.limitDown }
        val negative = limitDown + deepWeak

        root.addView(TextView(service).apply {
            text = (stock?.let { "${it.first} ${it.second} · " } ?: "") + sectorTitle
            textSize = 13f; typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.rgb(255, 211, 120)); setPadding(0, dp(5), 0, dp(8))
            maxLines = 2
        })
        val summary = LinearLayout(service).apply {
            orientation = LinearLayout.HORIZONTAL
            background = GradientDrawable().apply { setColor(Color.rgb(35, 47, 62)); cornerRadius = dp(8).toFloat() }
            setPadding(dp(5), dp(9), dp(5), dp(9))
        }
        fun metric(label: String, value: String, color: Int) {
            val cell = LinearLayout(service).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER }
            cell.addView(TextView(service).apply {
                text = value; textSize = 18f; typeface = Typeface.DEFAULT_BOLD; setTextColor(color)
            })
            cell.addView(TextView(service).apply { text = label; textSize = 9f; setTextColor(Color.LTGRAY) })
            summary.addView(cell, LinearLayout.LayoutParams(0, -2, 1f))
        }
        metric("昨日涨停", if (performance == null || !sectorFound) "—" else members.size.toString(), Color.WHITE)
        metric("今日均涨", avg?.let { String.format(java.util.Locale.CHINA, "%+.1f%%", it) } ?: "—",
            if (avg == null || avg >= 0.0) Color.rgb(255, 82, 92) else Color.rgb(75, 210, 135))
        metric("继续涨停", if (performance == null || !sectorFound) "—" else continued.toString(), Color.rgb(255, 100, 115))
        metric("负反馈", if (performance == null || !sectorFound) "—" else negative.toString(), Color.rgb(75, 210, 135))
        root.addView(summary, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(4) })

        if (performance != null && sectorFound) {
            root.addView(TextView(service).apply {
                text = "大幅走低（≤-5%）：$deepWeak 只 · 跌停：$limitDown 只 · 行情缺失：${members.count { it.changePct == null }}只"
                textSize = 10f; setTextColor(Color.rgb(255, 170, 150)); setPadding(dp(4), dp(2), dp(4), dp(6))
            })
        }

        when {
            stock == null -> {
                root.addView(TextView(service).apply {
                    text = "请先在同花顺打开要查看的个股页面，再点击右侧“卖”。"
                    textSize = 12f; setTextColor(Color.LTGRAY); setPadding(0, dp(10), 0, dp(10))
                })
            }
            performance == null -> {
                root.addView(TextView(service).apply {
                    text = if (performanceLoading) "正在读取昨日涨停名单及免费实时行情……" else "昨日名单数据暂不可用，点击刷新重试。"
                    textSize = 12f; setTextColor(Color.LTGRAY); setPadding(0, dp(10), 0, dp(10))
                })
                root.addView(Button(service).apply {
                    text = "刷新名单和行情"
                    setOnClickListener { loadYesterdayPerformance() }
                })
            }
            !sectorFound -> {
                val loading = sellSectorLoadingCode == stock.second
                root.addView(TextView(service).apply {
                    text = if (loading) "正在按股票代码识别所属行业/概念板块……"
                        else "该股票所属板块暂未识别，已停止显示全市场涨停名单。"
                    textSize = 12f; setTextColor(Color.LTGRAY); setPadding(0, dp(10), 0, dp(10))
                })
                if (!loading) root.addView(Button(service).apply {
                    text = "重新识别所属板块"
                    setOnClickListener { ensureSellSectorLoaded(stock.second, force = true) }
                })
            }
            members.isEmpty() -> {
                root.addView(TextView(service).apply {
                    text = "该股票所属板块昨天没有匹配到涨停股。不会显示其他板块或全市场名单。"
                    textSize = 12f; setTextColor(Color.LTGRAY); setPadding(0, dp(10), 0, dp(10))
                })
            }
            else -> {
                root.addView(TextView(service).apply {
                    text = "所属板块昨日涨停股 · 今日实时涨跌幅（点击跳转同花顺）"
                    textSize = 13f; typeface = Typeface.DEFAULT_BOLD
                    setTextColor(Color.WHITE); setPadding(0, dp(5), 0, dp(4))
                })
                val sellLeaderCode = members.maxByOrNull { it.stock.boards }?.stock?.code
                val sellFirstBoardCode = members.filter { it.stock.boards == 1 }
                    .minByOrNull { it.stock.sourceOrder }?.stock?.code
                members.sortedWith(compareByDescending<YesterdayPerformanceStock> { it.changePct ?: -999.0 })
                    .forEach { item ->
                        val pct = item.changePct?.let { String.format(java.util.Locale.CHINA, "%+.2f%%", it) } ?: "行情缺失"
                        val status = item.status
                        val board = boardLabel(item.stock)
                        addClickableStock(root, item.stock.name, item.stock.code, "$pct · $board · $status",
                            showReason = false, highlight = item.stock.code == sellLeaderCode ||
                                item.stock.code == sellFirstBoardCode)
                    }
            }
        }
        root.addView(TextView(service).apply {
            text = if (performance == null) "数据源：看盘吧 + 东方财富免费行情"
                else "${performance.dateLabel} · 行情更新 ${performance.updatedAt} · 按当前股票所属板块筛选"
            textSize = 10f; setTextColor(Color.GRAY); setPadding(0, dp(7), 0, 0)
        })
        showScrollable(root, dp(620))
        rendering = false
    }

    private fun loadYesterdayPerformance() {
        if (performanceLoading) return
        performanceLoading = true
        YesterdayPerformanceRepository.load { result ->
            performanceLoading = false
            if (result != null) yesterdayPerformance = result
            if (mode == PanelMode.SELL) renderSellPanel()
            else if (mode == PanelMode.MARKET) renderMarketPanel()
        }
    }
    private fun addLeaderWithIntraday(root: LinearLayout, leader: LadderStock, note: String) {
        addClickableStock(root, leader.name, leader.code, note, showReason = false)
        // Intraday chart hidden until a dependable per-stock series is available.
        // The supplied kanpanba page provides the limit-up/broken-board list and reasons.
    }

    private fun buySignal(code: String, ladderSectorName: String?): String {
        val market = sentiment ?: return "买入确认：数据尚未取得，暂不确认。"
        val limitDown = market.limitDownStocks.firstOrNull { it.code == code }
        val broken = market.brokenStocks.firstOrNull { it.code == code }
        val sealed = market.limitUpStocks.firstOrNull { it.code == code }
        val sectorName = sealed?.industry?.takeIf { it.isNotBlank() && it != "--" }
            ?: broken?.industry?.takeIf { it.isNotBlank() && it != "--" }
            ?: ladderSectorName
        val sectorSealed = market.limitUpStocks.count { it.industry == sectorName }
        val sectorBroken = market.brokenStocks.count { it.industry == sectorName }
        return when {
            limitDown != null -> "买入确认：未通过｜当前跌停，先观察止跌与承接。"
            broken != null -> "买入确认：未通过｜当前炸板，等待回封并确认板块不转弱。"
            sealed != null -> "买入确认：不追已封涨停｜等待开板换手后的再次确认。"
            sectorName != null && sectorSealed > sectorBroken && sectorSealed > 0 ->
                "买入确认：观察｜板块涨停${sectorSealed}只、炸板${sectorBroken}只；个股仍需分时放量和承接确认。"
            else -> "买入确认：未成立｜暂缺实时分时承接/均价数据，不把历史梯队当作买点。"
        }
    }

    private fun sellSignal(code: String, ladderSectorName: String?): String {
        val market = sentiment ?: return "卖出风险：数据尚未取得，暂不能判断。"
        val limitDown = market.limitDownStocks.firstOrNull { it.code == code }
        val broken = market.brokenStocks.firstOrNull { it.code == code }
        val sealed = market.limitUpStocks.firstOrNull { it.code == code }
        val sectorName = sealed?.industry?.takeIf { it.isNotBlank() && it != "--" }
            ?: broken?.industry?.takeIf { it.isNotBlank() && it != "--" }
            ?: ladderSectorName
        val sectorSealed = market.limitUpStocks.count { it.industry == sectorName }
        val sectorBroken = market.brokenStocks.count { it.industry == sectorName }
        return when {
            limitDown != null && limitDown.boards >= 2 ->
                "卖出风险：极高｜连续跌停${limitDown.boards}次。"
            limitDown != null -> "卖出风险：极高｜当前处于跌停池。"
            broken != null -> "卖出风险：偏高｜当前炸板，开板/失败记录${broken.failedCount}次。"
            sectorName != null && sectorBroken > sectorSealed ->
                "卖出风险：偏高｜所属板块炸板${sectorBroken}只，多于涨停${sectorSealed}只。"
            sealed != null && sealed.failedCount > 0 ->
                "卖出风险：留意｜虽已涨停，但记录到开板${sealed.failedCount}次。"
            else -> "卖出风险：暂未触发｜仍需结合实时分时、封单变化确认；本判断不含实时盘口。"
        }
    }

    private fun showScrollable(root: LinearLayout, maxHeight: Int) {
        val scroll = ScrollView(service).apply {
            isFillViewport = false
            clipToPadding = false
            setOnTouchListener { _, event -> markPanelInteraction(); false }
        }
        val content = LinearLayout(service).apply { orientation = LinearLayout.VERTICAL }
        // Keep the title/header fixed; only move the body into the scrolling area.
        while (root.childCount > 1) {
            val child = root.getChildAt(1)
            root.removeViewAt(1)
            content.addView(child)
        }
        scroll.addView(content, android.widget.FrameLayout.LayoutParams(-1, -2))
        // Use weight instead of a fixed body height. The previous fixed-height
        // child could exceed the actual overlay window after display scaling,
        // leaving the body clipped or apparently empty on some devices.
        // The scroll body fills the window; resizing the window changes only its viewport.
        // TextViews retain their original textSize and are never scaled.
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        val resizeHandle = TextView(service).apply {
            text = "↕"
            textSize = 18f
            gravity = Gravity.CENTER
            setTextColor(Color.rgb(175, 195, 218))
            background = GradientDrawable().apply {
                setColor(Color.argb(45, 150, 175, 205))
                cornerRadius = dp(7).toFloat()
            }
            var downY = 0f
            var startHeight = 0
            var startTop = 0
            setOnTouchListener { _, event ->
                markPanelInteraction()
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        downY = event.rawY
                        startHeight = panelLayoutParams?.height ?: maxHeight
                        startTop = panelLayoutParams?.y ?: panelY
                        true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val lp = panelLayoutParams
                        if (lp != null) {
                            val screenHeight = service.resources.displayMetrics.heightPixels
                            val minHeight = dp(180)
                            val maxAllowed = (screenHeight - dp(16) - startTop).coerceAtLeast(minHeight)
                            val newHeight = (startHeight + (event.rawY - downY).toInt())
                                .coerceIn(minHeight, maxAllowed)
                            lp.height = newHeight
                            try { panel?.let { wm.updateViewLayout(it, lp) } } catch (_: Exception) { }
                        }
                        true
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> true
                    else -> true
                }
            }
        }
        root.addView(resizeHandle, LinearLayout.LayoutParams(-1, dp(28)).apply {
            topMargin = dp(4)
        })
        val screenWidth = service.resources.displayMetrics.widthPixels
        val panelWidth = minOf(dp(420), (screenWidth - dp(66)).coerceAtLeast(dp(1)))
        val preferredHeight = rememberedPanelHeight.takeIf { it > 0 } ?: maxHeight
        val boundedHeight = minOf(preferredHeight, (service.resources.displayMetrics.heightPixels * 0.72f).toInt())
        root.measure(
            View.MeasureSpec.makeMeasureSpec(panelWidth, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(boundedHeight, View.MeasureSpec.EXACTLY)
        )
        showPanel(root, root.measuredHeight.coerceAtLeast(dp(180)))
        scroll.post {
            scroll.scrollTo(0, rememberedScrollY.coerceAtMost((content.height - scroll.height).coerceAtLeast(0)))
        }
    }

    private fun showPanel(root: View, requestedHeight: Int) {
        val screenWidth = service.resources.displayMetrics.widthPixels
        val screenHeight = service.resources.displayMetrics.heightPixels
        // Keep a permanent clear strip on the right for the floating controls.
        val panelWidth = minOf(dp(420), (screenWidth - dp(66)).coerceAtLeast(dp(1)))
        val panelHeight = minOf(requestedHeight, (screenHeight * 0.72f).toInt())
        val defaultPanelY = ((screenHeight - panelHeight) / 2).coerceAtLeast(dp(8))
        val params = WindowManager.LayoutParams(
            panelWidth,
            panelHeight,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            android.graphics.PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.LEFT
            x = panelX.coerceIn(0, (screenWidth - panelWidth).coerceAtLeast(0))
            y = if (this@FloatingMarketOverlay.panelY < 0) defaultPanelY
                else this@FloatingMarketOverlay.panelY.coerceIn(0, (screenHeight - panelHeight).coerceAtLeast(0))
        }
        this.panelX = params.x
        this.panelY = params.y
        panelLayoutParams = params
        try {
            wm.addView(root, params)
            panel = root
        } catch (_: Exception) {
            mode = PanelMode.CLOSED
        }
    }

    private fun loadMarketSentiment() {
        if (mode !in listOf(PanelMode.MARKET, PanelMode.BUY, PanelMode.SELL) || rendering) return
        MarketSentimentRepository.load { result ->
            sentiment = result
            when (mode) {
                PanelMode.MARKET -> renderMarketPanel()
                PanelMode.BUY -> renderBuyPanel()
                PanelMode.SELL -> renderSellPanel()
                else -> Unit
            }
        }
    }

    private fun loadData() {
        LadderDataRepository.load { result ->
            snapshot = result
            if (mode == PanelMode.SELL) renderSellPanel()
            else if (mode == PanelMode.BUY) renderBuyPanel()
            else if (mode == PanelMode.MARKET) renderMarketPanel()
        }
    }

    private fun removePanelView() {
        panel?.let { oldPanel ->
            panelLayoutParams?.let { lp ->
                rememberedPanelHeight = lp.height
                panelX = lp.x
                panelY = lp.y
            }
            if (oldPanel is LinearLayout) {
                for (i in 0 until oldPanel.childCount) {
                    val child = oldPanel.getChildAt(i)
                    if (child is ScrollView) { rememberedScrollY = child.scrollY; break }
                }
            }
            try { wm.removeView(oldPanel) } catch (_: Exception) { }
        }
        panel = null
        panelLayoutParams = null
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
        returnButton = null
        if (screenReceiverRegistered) {
            try { service.unregisterReceiver(screenReceiver) } catch (_: Exception) { }
            screenReceiverRegistered = false
        }
    }
}
