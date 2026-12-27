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
    private var snapshot: LadderSnapshot? = null
    private var leguSnapshot: LeguYesterdaySnapshot? = null
    private var leguLoading = false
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
            refreshHandler.postDelayed(this, 30_000L)
        }
    }

    private fun dp(v: Int) = (v * service.resources.displayMetrics.density).toInt()

    private fun addSignalCard(root: LinearLayout, title: String, message: String, accent: Int) {
        val card = LinearLayout(service).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = GradientDrawable().apply {
                setColor(Color.rgb(29, 39, 53))
                cornerRadius = dp(11).toFloat()
                setStroke(dp(1), Color.argb(150, Color.red(accent), Color.green(accent), Color.blue(accent)))
            }
        }
        card.addView(TextView(service).apply {
            text = title
            textSize = 11f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(accent)
        })
        card.addView(TextView(service).apply {
            text = message
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.rgb(242, 246, 250))
            setPadding(0, dp(4), 0, 0)
            setLineSpacing(dp(2).toFloat(), 1f)
        })
        root.addView(card, LinearLayout.LayoutParams(-1, -2).apply {
            topMargin = dp(5)
            bottomMargin = dp(8)
        })
    }

    private fun addMetricStrip(root: LinearLayout, metrics: List<Triple<String, String, Int>>) {
        val strip = LinearLayout(service).apply {
            orientation = LinearLayout.HORIZONTAL
            background = GradientDrawable().apply {
                setColor(Color.rgb(29, 39, 53))
                cornerRadius = dp(10).toFloat()
                setStroke(dp(1), Color.rgb(54, 70, 91))
            }
            setPadding(dp(4), dp(9), dp(4), dp(9))
        }
        metrics.forEach { (label, value, color) ->
            val cell = LinearLayout(service).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
            }
            cell.addView(TextView(service).apply {
                text = value
                textSize = 19f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(color)
                gravity = Gravity.CENTER
            })
            cell.addView(TextView(service).apply {
                text = label
                textSize = 10f
                setTextColor(Color.rgb(164, 178, 196))
                gravity = Gravity.CENTER
            })
            strip.addView(cell, LinearLayout.LayoutParams(0, -2, 1f))
        }
        root.addView(strip, LinearLayout.LayoutParams(-1, -2).apply {
            topMargin = dp(5)
            bottomMargin = dp(8)
        })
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

    private fun addClickableStock(root: LinearLayout, name: String, code: String, note: String = "", showReason: Boolean = true) {
        val row = LinearLayout(service).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(7), dp(10), dp(7))
            background = GradientDrawable().apply {
                setColor(Color.rgb(31, 43, 59))
                cornerRadius = dp(9).toFloat()
                setStroke(dp(1), Color.rgb(48, 65, 86))
            }
            setOnClickListener { onQuickJump(code) }
        }
        row.addView(TextView(service).apply {
            text = if (note.isBlank()) "$name  $code" else "$name  $code  $note"
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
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
                orientation = GradientDrawable.Orientation.TOP_BOTTOM
                colors = intArrayOf(Color.rgb(18, 27, 40), Color.rgb(13, 20, 31))
                cornerRadius = dp(16).toFloat()
                setStroke(dp(1), Color.rgb(65, 83, 106))
            }
        }
        val header = LinearLayout(service).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(2), 0, dp(2), dp(4))
        }
        header.addView(TextView(service).apply {
            text = title
            textSize = 17f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.rgb(245, 248, 252))
        }, LinearLayout.LayoutParams(0, dp(42), 1f))
        fun headerAction(label: String, action: () -> Unit): TextView = TextView(service).apply {
            text = label
            textSize = 11f
            gravity = Gravity.CENTER
            setTextColor(Color.rgb(204, 216, 230))
            setPadding(dp(10), dp(7), dp(10), dp(7))
            background = GradientDrawable().apply {
                setColor(Color.rgb(38, 51, 68))
                cornerRadius = dp(8).toFloat()
            }
            setOnClickListener { action() }
        }
        if (showBack) header.addView(headerAction("返回") { openMenu() }, LinearLayout.LayoutParams(-2, dp(32)).apply { rightMargin = dp(6) })
        header.addView(headerAction("关闭") { closePanel() }, LinearLayout.LayoutParams(-2, dp(32)))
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
        refreshHandler.removeCallbacks(periodicRefresh)
        refreshHandler.postDelayed(periodicRefresh, 30_000L)
    }

    private fun renderMarketPanel() {
        if (mode != PanelMode.MARKET || rendering) return
        removePanelView()
        rendering = true
        val root = basePanel("市场情绪 · 全市场")
        val market = sentiment
        val consecutiveLimitDowns = market?.limitDownStocks?.filter { it.boards >= 2 }.orEmpty()
        root.addView(TextView(service).apply {
            text = "连续跌停 · 2板及以上（${consecutiveLimitDowns.size}只）"
            textSize = 14f; typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.rgb(255, 130, 110)); setPadding(0, dp(3), 0, dp(4))
        })
        if (consecutiveLimitDowns.isEmpty()) {
            root.addView(TextView(service).apply {
                text = "暂无连续两个跌停及以上的股票"
                textSize = 11f; setTextColor(Color.LTGRAY); setPadding(0, 0, 0, dp(5))
            })
        } else {
            consecutiveLimitDowns.take(15).forEach { stock ->
                addClickableStock(root, stock.name, stock.code, "${stock.boards}连跌停", showReason = false)
            }
        }
        val summaryText = if (market == null) "市场数据读取中……" else {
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
        if (market != null) {
            addMetricStrip(root, listOf(
                Triple("涨停", market.limitUps?.toString() ?: "—", Color.rgb(255, 105, 125)),
                Triple("跌停", market.limitDowns?.toString() ?: "—", Color.rgb(86, 166, 245)),
                Triple("炸板", market.brokenBoards?.toString() ?: "—", Color.rgb(255, 174, 105)),
                Triple("封板率", market.sealRate?.let { String.format(java.util.Locale.CHINA, "%.0f%%", it) } ?: "—", Color.rgb(100, 211, 164))
            ))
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
        if (market != null) {
            val first = market.limitUpStocks.count { it.boards == 1 }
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
                    text = "${sector.name}  涨停${sector.limitUps}只"
                    textSize = 13f; typeface = Typeface.DEFAULT_BOLD
                    setTextColor(Color.rgb(255, 211, 120))
                    setPadding(0, dp(7), 0, dp(2))
                })
                sector.stocks.take(5).forEach { stock ->
                    addClickableStock(root, stock.name, stock.code,
                        if (stock.boards > 1) "${stock.boards}板" else "首板", showReason = false)
                }
            }
            if (market.brokenStocks.isNotEmpty()) {
                root.addView(TextView(service).apply {
                    text = "炸板观察"
                    textSize = 13f; typeface = Typeface.DEFAULT_BOLD
                    setTextColor(Color.rgb(255, 130, 110)); setPadding(0, dp(7), 0, dp(2))
                })
                market.brokenStocks.take(12).forEach { stock ->
                    addClickableStock(root, stock.name, stock.code, "炸板", showReason = false)
                }
            }
            if (market.limitDownStocks.isNotEmpty()) {
                root.addView(TextView(service).apply {
                    text = "跌停名单"
                    textSize = 13f; typeface = Typeface.DEFAULT_BOLD
                    setTextColor(Color.rgb(255, 130, 110)); setPadding(0, dp(7), 0, dp(2))
                })
                market.limitDownStocks.take(10).forEach { stock ->
                    addClickableStock(root, stock.name, stock.code,
                        if (stock.boards >= 2) "${stock.boards}连跌停" else "跌停", showReason = false)
                }
            }
        }
        root.addView(TextView(service).apply {
            text = if (market == null) "数据尚未加载" else "${market.dateLabel} · 更新 ${market.updatedAt} · ${market.source}"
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
        refreshHandler.postDelayed(periodicRefresh, 30_000L)
    }

    private fun renderBuyPanel() {
        if (mode != PanelMode.BUY || rendering) return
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
                text = stock.first + "（" + stock.second + "）"
                textSize = 17f; typeface = Typeface.DEFAULT_BOLD; setTextColor(Color.WHITE)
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
            val signal = buySignal(stock.second, matched?.name)
            val signalColor = when {
                signal.contains("未通过") || signal.contains("未成立") -> Color.rgb(255, 125, 115)
                signal.contains("观察") -> Color.rgb(255, 196, 95)
                else -> Color.rgb(93, 205, 157)
            }
            addSignalCard(root, "买入确认 · 辅助判断", signal, signalColor)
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
            addMetric("板块炸板", if (matched == null) "—" else matched.broken.toString(), Color.rgb(80, 205, 150))
            root.addView(summary, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
            root.addView(TextView(service).apply {
                text = "板块全部股票（前排优先 · 点击跳转同花顺）"
                textSize = 13f; typeface = Typeface.DEFAULT_BOLD
                setTextColor(Color.WHITE); setPadding(0, dp(5), 0, dp(4))
            })
            val members = matched?.stocks.orEmpty().sortedWith(
                compareByDescending<LadderStock> { it.boards }.thenBy { it.sourceOrder }
            )
            if (members.isEmpty()) {
                root.addView(TextView(service).apply {
                    text = if (data == null) "看盘吧数据读取中……" else "看盘吧暂未匹配到该股票所属板块。"
                    textSize = 12f; setTextColor(Color.LTGRAY); setPadding(0, dp(8), 0, dp(8))
                })
            } else {
                members.forEach { member ->
                    val note = when {
                        member.status.contains("炸板") || member.status.contains("冲击失败") -> "炸板"
                        member.boards > 1 -> member.boards.toString() + "板"
                        member.boards == 1 -> "首板"
                        else -> member.status
                    }
                    addClickableStock(root, member.name, member.code, note, showReason = true)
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
        if (leguSnapshot == null && !leguLoading) loadLeguYesterday()
        if (snapshot == null) loadData()
        refreshHandler.removeCallbacks(periodicRefresh)
        refreshHandler.postDelayed(periodicRefresh, 30_000L)
    }

    private fun renderSellPanel() {
        if (mode != PanelMode.SELL || rendering) return
        removePanelView()
        rendering = true
        val root = basePanel("板块梯队 · 今日表现", showBack = false)
        val stock = currentStock()
        val ladderSector = stock?.let { selected -> snapshot?.sectors?.firstOrNull { sector -> sector.stocks.any { it.code == selected.second } } }
        val sectorName = stock?.let { selected -> leguSnapshot?.stocks?.firstOrNull { it.code == selected.second }?.industry } ?: ladderSector?.name
        root.addView(TextView(service).apply {
            text = (sectorName ?: "当前股票所属板块") + " · 仅统计昨日该板块涨停股"
            textSize = 13f; typeface = Typeface.DEFAULT_BOLD; setTextColor(Color.rgb(255, 211, 120)); setPadding(0, dp(5), 0, dp(8))
        })
        if (stock != null) {
            val signal = sellSignal(stock.second, sectorName)
            val signalColor = when {
                signal.contains("极高") -> Color.rgb(255, 105, 105)
                signal.contains("偏高") -> Color.rgb(255, 166, 105)
                signal.contains("留意") -> Color.rgb(255, 202, 105)
                else -> Color.rgb(92, 199, 153)
            }
            addSignalCard(root, "当前个股 · 风险提示", signal, signalColor)
        }
        val members = leguSnapshot?.stocks.orEmpty().filter { sectorName == null || it.industry == sectorName }
        val avg = members.takeIf { it.isNotEmpty() }?.map { it.changePct }?.average()
        val continued = members.count { it.changePct >= 9.5 && it.boards >= 2 }
        val limitDown = members.count { it.changePct <= -9.5 }
        val deepWeak = members.count { it.changePct <= -5.0 && it.changePct > -9.5 }
        val negative = limitDown + deepWeak
        val summary = LinearLayout(service).apply {
            orientation = LinearLayout.HORIZONTAL
            background = GradientDrawable().apply { setColor(Color.rgb(35, 47, 62)); cornerRadius = dp(8).toFloat() }
            setPadding(dp(5), dp(9), dp(5), dp(9))
        }
        fun metric(label: String, value: String, color: Int) {
            val cell = LinearLayout(service).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER }
            cell.addView(TextView(service).apply { text = value; textSize = 18f; typeface = Typeface.DEFAULT_BOLD; setTextColor(color) })
            cell.addView(TextView(service).apply { text = label; textSize = 9f; setTextColor(Color.LTGRAY) })
            summary.addView(cell, LinearLayout.LayoutParams(0, -2, 1f))
        }
        metric("昨日入选", if (leguSnapshot == null) "—" else members.size.toString(), Color.WHITE)
        metric("今日平均涨幅", avg?.let { String.format(java.util.Locale.CHINA, "%+.1f%%", it) } ?: "—", Color.rgb(255, 100, 115))
        metric("今日继续涨停", if (leguSnapshot == null) "—" else continued.toString(), Color.rgb(255, 100, 115))
        metric("负反馈", if (leguSnapshot == null) "—" else negative.toString(), Color.rgb(255, 130, 110))
        root.addView(summary, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(4) })
        if (leguSnapshot != null) root.addView(TextView(service).apply {
            text = "大幅走低（≤-5%）：$deepWeak 只 · 跌停：$limitDown 只"
            textSize = 10f; setTextColor(Color.rgb(255, 170, 150)); setPadding(dp(4), dp(2), dp(4), dp(6))
        })
        if (leguSnapshot == null) {
            root.addView(TextView(service).apply {
                text = if (leguLoading) "正在读取乐咕乐股昨日涨停股及今日表现……" else "乐咕乐股数据暂不可用，点击刷新重试。"
                textSize = 12f; setTextColor(Color.LTGRAY); setPadding(0, dp(10), 0, dp(10))
            })
            root.addView(Button(service).apply { text = "刷新乐咕乐股数据"; setOnClickListener { loadLeguYesterday() } })
        } else if (members.isEmpty()) {
            root.addView(TextView(service).apply {
                text = "乐咕乐股已读取，但没有匹配到该板块昨日涨停股。请检查板块分类是否一致。"
                textSize = 12f; setTextColor(Color.LTGRAY); setPadding(0, dp(10), 0, dp(10))
            })
        } else {
            root.addView(TextView(service).apply {
                text = "个股今日表现（点击股票跳转同花顺）"
                textSize = 13f; typeface = Typeface.DEFAULT_BOLD; setTextColor(Color.WHITE); setPadding(0, dp(5), 0, dp(4))
            })
            val sortedMembers = members.sortedByDescending { it.changePct }
            val leaderCode = members.filter { it.boards >= 2 }
                .maxWithOrNull(compareBy<LeguYesterdayStock> { it.boards }.thenBy { it.changePct })?.code
            val firstBoardCode = sortedMembers.firstOrNull { it.boards == 1 }?.code
            sortedMembers.forEach { item ->
                addSellPerformanceRow(root, item, item.code == leaderCode, item.code == firstBoardCode)
            }
        }
        root.addView(TextView(service).apply {
            text = if (leguSnapshot == null) "数据源：乐咕乐股" else leguSnapshot!!.dateLabel + " · 数据源：乐咕乐股连板天梯"
            textSize = 10f; setTextColor(Color.GRAY); setPadding(0, dp(7), 0, 0)
        })
        showScrollable(root, dp(620))
        rendering = false
    }


    private fun addSellPerformanceRow(root: LinearLayout, item: LeguYesterdayStock, isLeader: Boolean, isFirstBoard: Boolean) {
        val row = LinearLayout(service).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(8), dp(10), dp(8))
            background = GradientDrawable().apply {
                setColor(Color.rgb(31, 43, 59))
                cornerRadius = dp(9).toFloat()
                setStroke(dp(1), if (isLeader || isFirstBoard) Color.rgb(135, 62, 70) else Color.rgb(48, 65, 86))
            }
            setOnClickListener { onQuickJump(item.code) }
        }
        val name = TextView(service).apply {
            text = item.name
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(if (isLeader || isFirstBoard) Color.rgb(255, 105, 115) else Color.WHITE)
            maxLines = 1
        }
        row.addView(name, LinearLayout.LayoutParams(0, -2, 1f))
        val tagText = when {
            isLeader -> "龙头"
            item.boards == 1 -> "首板"
            item.boards >= 2 -> item.boardLabel
            else -> item.status
        }
        row.addView(TextView(service).apply {
            text = tagText
            textSize = 10f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(if (isLeader || isFirstBoard) Color.rgb(255, 105, 115) else Color.rgb(190, 205, 220))
            setPadding(dp(5), dp(3), dp(5), dp(3))
            background = GradientDrawable().apply {
                setColor(if (isLeader || isFirstBoard) Color.rgb(69, 34, 43) else Color.rgb(43, 57, 74))
                cornerRadius = dp(5).toFloat()
            }
        })
        val pctColor = when {
            item.changePct > 0.001 -> Color.rgb(255, 91, 108)
            item.changePct < -0.001 -> Color.rgb(76, 205, 143)
            else -> Color.rgb(190, 199, 210)
        }
        row.addView(TextView(service).apply {
            text = String.format(java.util.Locale.CHINA, "%+.2f%%", item.changePct)
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(pctColor)
            gravity = Gravity.RIGHT or Gravity.CENTER_VERTICAL
            setPadding(dp(8), 0, 0, 0)
        })
        root.addView(row, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(3) })
    }

    private fun loadLeguYesterday() {
        if (leguLoading) return
        leguLoading = true
        LeguYesterdayRepository.load { result ->
            leguLoading = false
            leguSnapshot = result
            if (mode == PanelMode.SELL) renderSellPanel()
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
            isFillViewport = true
            clipToPadding = false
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
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        showPanel(root, maxHeight + dp(100))
    }

    private fun showPanel(root: View, requestedHeight: Int) {
        val screenWidth = service.resources.displayMetrics.widthPixels
        val screenHeight = service.resources.displayMetrics.heightPixels
        // Keep a permanent clear strip on the right for the floating controls.
        val panelWidth = minOf(dp(420), (screenWidth - dp(66)).coerceAtLeast(dp(1)))
        val panelHeight = minOf(requestedHeight, (screenHeight * 0.78f).toInt())
        val panelY = ((screenHeight - panelHeight) / 2).coerceAtLeast(dp(8))
        val params = WindowManager.LayoutParams(
            panelWidth,
            panelHeight,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            android.graphics.PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.TOP or Gravity.LEFT; x = dp(8); y = panelY }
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
        returnButton = null
        if (screenReceiverRegistered) {
            try { service.unregisterReceiver(screenReceiver) } catch (_: Exception) { }
            screenReceiverRegistered = false
        }
    }
}
