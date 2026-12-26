package com.stockquickjump

import android.accessibilityservice.AccessibilityService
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
    private val currentStock: () -> Pair<String, String>?
) {
    private val wm = service.getSystemService(WindowManager::class.java)
    private var bubble: View? = null
    private var bubbleParams: WindowManager.LayoutParams? = null
    private var panel: View? = null
    private var snapshot: LadderSnapshot? = null
    private var sentiment: MarketSentimentSnapshot? = null
    private var liveSnapshot: FreeQuoteSnapshot? = null
    private val refreshHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private var mode: PanelMode = PanelMode.CLOSED
    private var rendering = false

    private enum class PanelMode { CLOSED, MENU, MARKET, BUY, SELL }

    private val periodicRefresh = object : Runnable {
        override fun run() {
            if (mode != PanelMode.MARKET) return
            loadMarketSentiment()
            refreshHandler.postDelayed(this, 30_000L)
        }
    }

    private fun dp(v: Int) = (v * service.resources.displayMetrics.density).toInt()

    private fun addClickableStock(root: LinearLayout, name: String, code: String, note: String = "") {
        val row = LinearLayout(service).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(6), dp(3), dp(4), dp(3))
            background = GradientDrawable().apply {
                setColor(Color.rgb(35, 47, 62))
                cornerRadius = dp(7).toFloat()
            }
        }
        val label = TextView(service).apply {
            text = if (note.isBlank()) "$name  $code" else "$name  $code  $note"
            textSize = 12f
            setTextColor(Color.WHITE)
            setPadding(dp(3), dp(3), dp(4), dp(3))
            setOnClickListener { onQuickJump(code) }
        }
        row.addView(label, LinearLayout.LayoutParams(0, dp(48), 1f))
        val chart = LinearLayout(service).apply {
            gravity = Gravity.CENTER
            addView(TextView(service).apply {
                text = "分时读取中"
                textSize = 9f
                setTextColor(Color.LTGRAY)
            })
        }
        row.addView(chart, LinearLayout.LayoutParams(dp(112), dp(48)))
        root.addView(row, LinearLayout.LayoutParams(-1, dp(52)).apply {
            topMargin = dp(3)
        })
        MinuteLineRepository.load(code) { line ->
            if (chart.parent != null) {
                chart.removeAllViews()
                if (line.points.size >= 2) {
                    chart.addView(MinuteSparklineView(service, line),
                        LinearLayout.LayoutParams(-1, -1))
                } else {
                    chart.addView(TextView(service).apply {
                        text = "分时暂无"
                        textSize = 9f
                        setTextColor(Color.LTGRAY)
                        gravity = Gravity.CENTER
                    })
                }
            }
        }
    }

    fun attach() {
        if (bubble != null) return
        val bar = LinearLayout(service).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(3), dp(4), dp(3), dp(4))
            alpha = 0.76f
            background = GradientDrawable().apply {
                setColor(Color.argb(175, 22, 29, 40))
                cornerRadius = dp(18).toFloat()
                setStroke(dp(1), Color.argb(150, 100, 120, 145))
            }
        }
        val params = WindowManager.LayoutParams(
            dp(42), dp(122), WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            android.graphics.PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.RIGHT or Gravity.TOP
            x = dp(4)
            y = (service.resources.displayMetrics.heightPixels - dp(122)) / 2
        }
        bubbleParams = params
        fun addSideButton(label: String, color: Int, action: () -> Unit) {
            val button = TextView(service).apply {
                text = label
                textSize = 13f
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                setTextColor(Color.WHITE)
                alpha = 0.82f
                background = GradientDrawable().apply {
                    setColor(Color.argb(205, Color.red(color), Color.green(color), Color.blue(color)))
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
                                    service.resources.displayMetrics.heightPixels - dp(122))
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
        }
        addSideButton("市", Color.rgb(30, 105, 190)) { openMarketPanel() }
        addSideButton("买", Color.rgb(38, 145, 105)) { openBuyPanel() }
        addSideButton("卖", Color.rgb(190, 75, 65)) { openSellPanel() }
        try { wm.addView(bar, params); bubble = bar } catch (_: Exception) { }
    }

    fun update(snapshot: LadderSnapshot?) {
        this.snapshot = snapshot
        if (mode == PanelMode.BUY) renderBuyPanel() else if (mode == PanelMode.SELL) renderSellPanel()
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
                    text = "${sector.name}  涨停${sector.limitUps}只"
                    textSize = 13f; typeface = Typeface.DEFAULT_BOLD
                    setTextColor(Color.rgb(255, 211, 120))
                    setPadding(0, dp(7), 0, dp(2))
                })
                sector.stocks.take(5).forEach { stock ->
                    addClickableStock(root, stock.name, stock.code,
                        if (stock.boards > 1) "${stock.boards}板" else "首板")
                }
            }
            if (market.brokenStocks.isNotEmpty()) {
                root.addView(TextView(service).apply {
                    text = "炸板观察"
                    textSize = 13f; typeface = Typeface.DEFAULT_BOLD
                    setTextColor(Color.rgb(255, 130, 110)); setPadding(0, dp(7), 0, dp(2))
                })
                market.brokenStocks.take(12).forEach { stock ->
                    addClickableStock(root, stock.name, stock.code, "炸板")
                }
            }
            if (market.limitDownStocks.isNotEmpty()) {
                root.addView(TextView(service).apply {
                    text = "跌停名单"
                    textSize = 13f; typeface = Typeface.DEFAULT_BOLD
                    setTextColor(Color.rgb(255, 130, 110)); setPadding(0, dp(7), 0, dp(2))
                })
                market.limitDownStocks.take(10).forEach { stock ->
                    addClickableStock(root, stock.name, stock.code, "跌停")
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
    }

    private fun renderBuyPanel() {
        if (mode != PanelMode.BUY || rendering) return
        removePanelView()
        rendering = true
        val root = basePanel("买入信号")
        val stock = currentStock()
        if (stock == null) {
            root.addView(TextView(service).apply {
                text = "暂未识别当前股票。请先切换到同花顺个股分时或日K界面。"
                textSize = 13f; setTextColor(Color.WHITE); setPadding(0, dp(12), 0, dp(12))
            })
        } else {
            root.addView(TextView(service).apply {
                text = "${stock.first}（${stock.second}） · 点击跳转K线"
                textSize = 18f; typeface = Typeface.DEFAULT_BOLD; setTextColor(Color.WHITE)
                setPadding(0, dp(6), 0, dp(8))
                setOnClickListener { onQuickJump(stock.second) }
            })
            addClickableStock(root, stock.first, stock.second, "当前股")
            val data = snapshot
            val matched = data?.sectors?.firstOrNull { sector -> sector.stocks.any { it.code == stock.second } }
            val leaders = matched?.stocks
                ?.sortedWith(compareByDescending<LadderStock> { it.boards }.thenBy { it.sourceOrder })
                ?.take(4).orEmpty()
            root.addView(TextView(service).apply {
                text = "所属板块：${matched?.name ?: "暂未匹配"}"
                textSize = 13f; setTextColor(Color.rgb(255, 211, 120)); setPadding(0, dp(6), 0, dp(5))
            })
            root.addView(TextView(service).apply {
                text = "板块前排（点击名称跳转同花顺日K）"
                textSize = 13f; typeface = Typeface.DEFAULT_BOLD
                setTextColor(Color.WHITE); setPadding(0, dp(5), 0, dp(3))
            })
            if (leaders.isEmpty()) {
                root.addView(TextView(service).apply {
                    text = "暂无可靠数据"; textSize = 12f; setTextColor(Color.LTGRAY)
                })
            } else leaders.forEach { leader ->
                addClickableStock(root, leader.name, leader.code,
                    if (leader.boards > 1) "${leader.boards}板" else "首板")
            }
            root.addView(TextView(service).apply {
                text = "买入观察：板块前排保持强势、个股回落后承接持续、成交重新放大，并重新站回分时均价或关键压力位时，再观察是否形成有效买点。"
                textSize = 12f; setTextColor(Color.rgb(130, 220, 165)); setPadding(dp(8), dp(8), dp(8), dp(8))
                background = GradientDrawable().apply { setColor(Color.rgb(35, 47, 62)); cornerRadius = dp(8).toFloat() }
            })
        }
        showScrollable(root, dp(360))
        rendering = false
    }

    private fun openSellPanel() {
        closePanel()
        mode = PanelMode.SELL
        renderSellPanel()
        val stock = currentStock()
        if (stock != null) {
            FreeQuoteRepository.start(service, stock.second) { live ->
                liveSnapshot = live
                if (mode == PanelMode.SELL) renderSellPanel()
            }
        }
        if (snapshot == null) loadData()
    }

    private fun renderSellPanel() {
        if (mode != PanelMode.SELL || rendering) return
        removePanelView()
        rendering = true
        val root = basePanel("买卖确认 · 当前股票")
        val stock = currentStock()
        if (stock == null) {
            root.addView(TextView(service).apply {
                text = "暂未识别当前股票。请先切换到同花顺个股分时或日K界面，再打开本面板。"
                textSize = 13f; setTextColor(Color.WHITE); setPadding(0, dp(12), 0, dp(12))
            })
        } else {
            root.addView(TextView(service).apply {
                text = "${stock.first}（${stock.second}） · 点击跳转K线"
                textSize = 18f; typeface = Typeface.DEFAULT_BOLD; setTextColor(Color.WHITE)
                setPadding(0, dp(6), 0, dp(8))
                setOnClickListener { onQuickJump(stock.second) }
            })
            addClickableStock(root, stock.first, stock.second, "当前股")
            root.addView(Button(service).apply {
                text = "快跳当前股"
                setOnClickListener { onQuickJump(stock.second) }
            }, LinearLayout.LayoutParams(-1, dp(42)))

            val data = snapshot
            val matched = data?.sectors?.firstOrNull { sector -> sector.stocks.any { it.code == stock.second } }
            val target = matched?.stocks?.firstOrNull { it.code == stock.second }
            val leaders = matched?.stocks
                ?.sortedWith(compareByDescending<LadderStock> { it.boards }.thenBy { it.sourceOrder })
                ?.take(4).orEmpty()
            val brokenLeaders = leaders.count { it.status == "炸板" || it.status == "冲击失败" }
            val sealedLeaders = leaders.count { it.status == "封板" || it.status == "封板（曾炸）" || it.status == "一字板" }

            root.addView(TextView(service).apply {
                text = "一、板块与前排（昨日收盘梯队参考）"
                textSize = 14f; typeface = Typeface.DEFAULT_BOLD; setTextColor(Color.WHITE)
                setPadding(0, dp(10), 0, dp(5))
            })
            val sectorText = when {
                matched == null -> "板块关联：未匹配到昨日梯队，暂不能判断板块强弱。"
                matched.sealed == 0 && matched.broken > 0 -> "板块状态：昨日梯队封板为零、炸板/冲击失败 ${matched.broken} 只，偏弱。"
                matched.broken > matched.sealed -> "板块状态：昨日梯队炸板/冲击失败（${matched.broken}）多于封板（${matched.sealed}），分歧偏大。"
                else -> "板块状态：昨日梯队封板 ${matched.sealed} 只、炸板/冲击失败 ${matched.broken} 只，历史梯队相对占优；不代表盘中实时强度。"
            }
            root.addView(TextView(service).apply {
                text = sectorText
                textSize = 12f; setTextColor(Color.rgb(255, 211, 120)); setPadding(dp(8), dp(5), dp(8), dp(5))
            })
            root.addView(TextView(service).apply {
                text = "板块前排（点击名称跳转同花顺日K）"
                textSize = 12f; typeface = Typeface.DEFAULT_BOLD
                setTextColor(Color.WHITE); setPadding(dp(8), dp(4), dp(8), dp(2))
            })
            if (leaders.isEmpty()) {
                root.addView(TextView(service).apply {
                    text = "暂无可靠匹配"; textSize = 12f; setTextColor(Color.LTGRAY)
                })
            } else leaders.forEach { leader ->
                addClickableStock(root, leader.name, leader.code,
                    "${if (leader.boards > 0) leader.boards.toString() + "板" else "首板"} · ${leader.status}")
            }

            root.addView(TextView(service).apply {
                text = "二、当前个股诊断"
                textSize = 14f; typeface = Typeface.DEFAULT_BOLD; setTextColor(Color.WHITE)
                setPadding(0, dp(10), 0, dp(5))
            })
            val historicalStatus = target?.status ?: "未进入昨日梯队"
            val diagnosis = when {
                target == null -> "个股状态：昨日梯队未匹配。需要实时分时、成交和盘口数据才能判断是个股掉队还是正常分歧。"
                target.status == "炸板" || target.status == "冲击失败" ->
                    "个股状态：昨日记录为${target.status}。若盘中板块和前排仍强、个股回落后有持续承接并重新放量上攻，才可列入分歧修复观察；不能仅凭回拉认定洗盘。"
                target.status == "封板（曾炸）" ->
                    "个股状态：昨日曾炸后封住。说明曾有分歧，不等于今天仍强；需核对当前封单、回封质量及板块同步性。"
                else -> "个股状态：昨日记录为${historicalStatus}。该记录只作背景，不能替代当前分时判断。"
            }
            root.addView(TextView(service).apply {
                text = diagnosis
                textSize = 12f; setTextColor(Color.rgb(225, 232, 240)); setPadding(dp(8), dp(5), dp(8), dp(5))
            })


            root.addView(TextView(service).apply {
                text = "三、免费实时五档与封单监控（东方财富公开行情）"
                textSize = 14f; typeface = Typeface.DEFAULT_BOLD; setTextColor(Color.WHITE)
                setPadding(0, dp(10), 0, dp(5))
            })
            val live = liveSnapshot
            val liveText = if (live == null) {
                "正在读取免费盘口数据……"
            } else if (live.error != null) {
                "免费行情暂不可用：${live.error}\n接口可能临时限流，稍后自动重试。"
            } else {
                val price = live.lastPrice?.let { String.format(java.util.Locale.CHINA, "%.2f", it) } ?: "—"
                val limit = live.limitUpPrice?.let { String.format(java.util.Locale.CHINA, "%.2f", it) } ?: "—"
                val seal = String.format(java.util.Locale.CHINA, "%.0f", live.sealQuantity)
                val sealDelta = live.sealChangePercent?.let { String.format(java.util.Locale.CHINA, "%+.1f%%", it) } ?: "等待下一次采样"
                val bidLevels = live.bids.joinToString("  ") { "买${it.level} ${String.format(java.util.Locale.CHINA, "%.2f", it.price)}×${String.format(java.util.Locale.CHINA, "%.0f", it.quantity)}" }
                val askLevels = live.asks.joinToString("  ") { "卖${it.level} ${String.format(java.util.Locale.CHINA, "%.2f", it.price)}×${String.format(java.util.Locale.CHINA, "%.0f", it.quantity)}" }
                val sealStatus = when {
                    live.isSealed && live.sealChangePercent != null && live.sealChangePercent <= -20.0 -> "封单明显减少，注意开板风险"
                    live.isSealed && live.sealChangePercent != null && live.sealChangePercent < -5.0 -> "封单有所减少，继续观察"
                    live.isSealed -> "当前封板，观察封单变化"
                    else -> "当前未处于涨停封板状态"
                }
                "数据源：${live.source} · ${live.updatedAt}\n最新价：$price  涨停价：$limit\n状态：$sealStatus\n封单量：$seal 手（变化 $sealDelta）\n买盘五档：${bidLevels.ifBlank { "暂无" }}\n卖盘五档：${askLevels.ifBlank { "暂无" }}\n买五档合计：${String.format(java.util.Locale.CHINA, "%.0f", live.bidTotal)} 手  卖五档合计：${String.format(java.util.Locale.CHINA, "%.0f", live.askTotal)} 手"
            }
            root.addView(TextView(service).apply {
                text = liveText
                textSize = 12f; setTextColor(Color.rgb(150, 215, 245)); setPadding(dp(8), dp(6), dp(8), dp(6))
                background = GradientDrawable().apply { setColor(Color.rgb(35, 47, 62)); cornerRadius = dp(8).toFloat() }
            })

            root.addView(TextView(service).apply {
                text = "四、买入确认 / 卖出风险（实时观察条件）"
                textSize = 14f; typeface = Typeface.DEFAULT_BOLD; setTextColor(Color.WHITE)
                setPadding(0, dp(10), 0, dp(5))
            })
            val buyRules = "买入确认观察：①板块指数与涨停前排没有同步转弱；②个股炸板后回落幅度收敛、低位承接持续；③成交重新放大且主动买盘增强；④重新站回关键分时均价/压力位并出现有效回封。"
            val sellRules = "卖出风险观察：①板块前排批量炸板或高标跳水；②个股反复开板、封单持续减少；③回落放量、反抽无量且弱于板块；④跌破分时均价后无法收回。"
            root.addView(TextView(service).apply {
                text = buyRules
                textSize = 12f; setTextColor(Color.rgb(130, 220, 165)); setPadding(dp(8), dp(5), dp(8), dp(5))
            })
            root.addView(TextView(service).apply {
                text = sellRules
                textSize = 12f; setTextColor(Color.rgb(255, 150, 130)); setPadding(dp(8), dp(5), dp(8), dp(5))
            })

            val preliminary = when {
                matched != null && matched.broken > matched.sealed && brokenLeaders >= 2 ->
                    "初步倾向：板块/前排历史梯队偏弱，优先防范板块退潮；不是实时结论。"
                matched != null && sealedLeaders > brokenLeaders && (target?.status == "炸板" || target?.status == "冲击失败") ->
                    "初步倾向：板块历史梯队相对占优、个股曾炸板，列入个股分歧观察；是否洗盘尚不能确认。"
                else -> "初步倾向：证据不足，暂不判定洗盘或退潮，等待实时信号。"
            }
            root.addView(TextView(service).apply {
                text = preliminary
                textSize = 12f; typeface = Typeface.DEFAULT_BOLD; setTextColor(Color.WHITE)
                setPadding(dp(8), dp(8), dp(8), dp(8))
                background = GradientDrawable().apply { setColor(Color.rgb(48, 59, 73)); cornerRadius = dp(8).toFloat() }
            })
        }
        root.addView(TextView(service).apply {
            text = "数据边界：五档数据来自东方财富公开网页行情接口，APP 每 5 秒采样一次；接口可能延迟、限流或变更。封单量按涨停价买一挂单量估算，不是逐笔委托队列；数量减少可能来自成交或撤单，不能单凭它认定主力撤单。昨日梯队仅作历史背景，不代表实时板块强度。"
            textSize = 11f; setTextColor(Color.rgb(255, 180, 120)); setPadding(0, dp(10), 0, dp(4))
        })
        showScrollable(root, dp(620))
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
            else if (mode == PanelMode.BUY) renderBuyPanel()
        }
    }

    private fun removePanelView() {
        panel?.let { try { wm.removeView(it) } catch (_: Exception) { } }
        panel = null
    }

    private fun closePanel() {
        refreshHandler.removeCallbacks(periodicRefresh)
        FreeQuoteRepository.stop()
        liveSnapshot = null
        removePanelView()
        mode = PanelMode.CLOSED
    }

    fun dismiss() {
        closePanel()
        bubble?.let { try { wm.removeView(it) } catch (_: Exception) { } }
        bubble = null
    }
}
