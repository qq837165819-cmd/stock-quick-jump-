package com.stockquickjump

import android.content.Context
import android.os.Handler
import android.os.Looper
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

data class TickDbLevel(val price: Double, val quantity: Double)

data class TickDbLiveSnapshot(
    val symbol: String,
    val lastPrice: Double?,
    val previousClose: Double?,
    val timestamp: Long?,
    val bids: List<TickDbLevel>,
    val asks: List<TickDbLevel>,
    val lastTradePrice: Double?,
    val lastTradeQuantity: Double?,
    val lastTradeSide: String?,
    val buyVolume: Double,
    val sellVolume: Double,
    val updatedAt: Long,
    val bidChangePercent: Double?,
    val askChangePercent: Double?,
    val connection: String
) {
    val bidQuantity: Double get() = bids.sumOf { it.quantity }
    val askQuantity: Double get() = asks.sumOf { it.quantity }
    val bidAskRatio: Double? get() = if (askQuantity > 0) bidQuantity / askQuantity else null
}

object TickDbRealtimeRepository {
    private val main = Handler(Looper.getMainLooper())
    private val client = OkHttpClient.Builder()
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .pingInterval(20, TimeUnit.SECONDS)
        .build()
    private var socket: WebSocket? = null
    private var activeSymbol: String? = null
    private var activeKey: String? = null
    private var callback: ((TickDbLiveSnapshot) -> Unit)? = null
    private var reconnectTask: Runnable? = null
    private var reconnectAttempt = 0
    private var stopped = true
    private var snapshot: TickDbLiveSnapshot? = null
    private var buyVolume = 0.0
    private var sellVolume = 0.0
    private var previousBidQuantity: Double? = null
    private var previousAskQuantity: Double? = null

    @Synchronized
    fun start(context: Context, symbol: String, onUpdate: (TickDbLiveSnapshot) -> Unit) {
        val key = TickDbKeyStore.read(context)
        if (key.isNullOrBlank()) {
            onUpdate(emptySnapshot(symbol, "未配置 TickDB API Key"))
            return
        }
        val normalized = normalizeSymbol(symbol)
        if (normalized.isBlank()) {
            onUpdate(emptySnapshot(symbol, "股票代码格式无法识别"))
            return
        }
        if (!stopped && activeSymbol == normalized && activeKey == key) {
            callback = onUpdate
            snapshot?.let(onUpdate)
            return
        }
        stop()
        stopped = false
        activeSymbol = normalized
        activeKey = key
        callback = onUpdate
        reconnectAttempt = 0
        buyVolume = 0.0
        sellVolume = 0.0
        previousBidQuantity = null
        previousAskQuantity = null
        snapshot = emptySnapshot(normalized, "正在连接 TickDB…")
        connect()
    }

    @Synchronized
    fun stop() {
        stopped = true
        reconnectTask?.let { main.removeCallbacks(it) }
        reconnectTask = null
        socket?.close(1000, "panel closed")
        socket = null
        callback = null
        activeSymbol = null
        activeKey = null
    }

    private fun connect() {
        if (stopped) return
        val key = activeKey ?: return
        val url = "wss://api.tickdb.ai/v1/realtime?api_key=" + URLEncoder.encode(key, "UTF-8")
        val request = Request.Builder().url(url).build()
        socket = client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                reconnectAttempt = 0
                val symbol = activeSymbol ?: return
                listOf("ticker", "depth", "trade").forEach { channel ->
                    val message = JSONObject()
                        .put("cmd", "subscribe")
                        .put("data", JSONObject().put("channel", channel).put("symbols", JSONArray().put(symbol)))
                    webSocket.send(message.toString())
                }
                publish(connection = "实时连接正常，订阅 ticker/depth/trade")
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                handleMessage(webSocket, text)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                scheduleReconnect("连接关闭：$reason")
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                scheduleReconnect("连接失败：${t.message ?: "网络异常"}")
            }
        })
    }

    private fun handleMessage(webSocket: WebSocket, raw: String) {
        val root = runCatching { JSONObject(raw) }.getOrNull() ?: return
        val cmd = root.optString("cmd", "")
        if (cmd.equals("ping", true)) {
            webSocket.send(JSONObject().put("cmd", "pong").toString())
            return
        }
        val data = root.optJSONObject("data") ?: root
        val current = snapshot ?: emptySnapshot(activeSymbol.orEmpty(), "等待行情")
        val next = when (cmd.lowercase()) {
            "ticker" -> current.copy(
                lastPrice = data.number("last_price", "price") ?: current.lastPrice,
                previousClose = data.number("prev_close", "previous_close") ?: current.previousClose,
                timestamp = data.longValue("timestamp") ?: current.timestamp,
                updatedAt = System.currentTimeMillis()
            )
            "depth" -> {
                val bids = parseLevels(data.optJSONArray("bids") ?: data.optJSONArray("buy"))
                val asks = parseLevels(data.optJSONArray("asks") ?: data.optJSONArray("sell"))
                val bidTotal = bids.sumOf { it.quantity }
                val askTotal = asks.sumOf { it.quantity }
                val bidDelta = changePercent(previousBidQuantity, bidTotal)
                val askDelta = changePercent(previousAskQuantity, askTotal)
                previousBidQuantity = bidTotal
                previousAskQuantity = askTotal
                current.copy(
                    bids = bids,
                    asks = asks,
                    bidChangePercent = bidDelta,
                    askChangePercent = askDelta,
                    timestamp = data.longValue("timestamp") ?: current.timestamp,
                    updatedAt = System.currentTimeMillis()
                )
            }
            "trade" -> {
                val side = data.optString("side", data.optString("direction", "")).lowercase()
                val qty = data.number("quantity", "volume", "size", "qty") ?: 0.0
                if (side.contains("buy") || side == "b" || side.contains("买")) buyVolume += qty
                if (side.contains("sell") || side == "s" || side.contains("卖")) sellVolume += qty
                current.copy(
                    lastTradePrice = data.number("price", "last_price") ?: current.lastTradePrice,
                    lastTradeQuantity = qty.takeIf { it > 0 } ?: current.lastTradeQuantity,
                    lastTradeSide = side.ifBlank { current.lastTradeSide },
                    buyVolume = buyVolume,
                    sellVolume = sellVolume,
                    timestamp = data.longValue("timestamp") ?: current.timestamp,
                    updatedAt = System.currentTimeMillis()
                )
            }
            else -> {
                val error = root.optString("message", root.optString("error", ""))
                if (error.isNotBlank()) current.copy(connection = error) else return
            }
        }
        snapshot = next.copy(connection = "实时数据接收中")
        callback?.let { listener -> main.post { listener(snapshot ?: next) } }
    }

    private fun parseLevels(array: JSONArray?): List<TickDbLevel> {
        if (array == null) return emptyList()
        val result = mutableListOf<TickDbLevel>()
        for (i in 0 until array.length()) {
            val item = array.opt(i)
            val price: Double?
            val quantity: Double?
            if (item is JSONArray) {
                price = item.optDouble(0, Double.NaN).takeIf { !it.isNaN() }
                quantity = item.optDouble(1, Double.NaN).takeIf { !it.isNaN() }
            } else if (item is JSONObject) {
                price = item.number("price", "p")
                quantity = item.number("quantity", "volume", "size", "qty", "q")
            } else continue
            if (price != null && quantity != null) result.add(TickDbLevel(price, quantity))
        }
        return result
    }

    private fun scheduleReconnect(reason: String) {
        if (stopped) return
        publish(connection = reason)
        if (reconnectTask != null) return
        val delay = (1000L shl reconnectAttempt.coerceAtMost(5)).coerceAtMost(30_000L)
        reconnectAttempt++
        reconnectTask = Runnable {
            reconnectTask = null
            connect()
        }.also { main.postDelayed(it, delay) }
    }

    @Synchronized
    private fun publish(connection: String) {
        val current = snapshot ?: emptySnapshot(activeSymbol.orEmpty(), connection)
        snapshot = current.copy(connection = connection, updatedAt = System.currentTimeMillis())
        val value = snapshot ?: return
        callback?.let { listener -> main.post { listener(value) } }
    }

    private fun emptySnapshot(symbol: String, state: String) = TickDbLiveSnapshot(
        symbol, null, null, null, emptyList(), emptyList(), null, null, null,
        0.0, 0.0, System.currentTimeMillis(), null, null, state
    )

    private fun changePercent(previous: Double?, current: Double): Double? {
        if (previous == null || previous <= 0.0) return null
        return (current - previous) * 100.0 / previous
    }

    private fun normalizeSymbol(code: String): String {
        val value = code.trim().uppercase()
        if (value.contains(".")) return value
        return when {
            value.startsWith("6") || value.startsWith("9") -> "$value.SH"
            value.startsWith("0") || value.startsWith("2") || value.startsWith("3") -> "$value.SZ"
            value.startsWith("4") || value.startsWith("8") -> "$value.BJ"
            else -> ""
        }
    }

    private fun JSONObject.number(vararg names: String): Double? {
        for (name in names) {
            if (!has(name) || isNull(name)) continue
            val value = opt(name)
            val parsed = when (value) {
                is Number -> value.toDouble()
                is String -> value.toDoubleOrNull()
                else -> null
            }
            if (parsed != null && parsed.isFinite()) return parsed
        }
        return null
    }

    private fun JSONObject.longValue(name: String): Long? {
        if (!has(name) || isNull(name)) return null
        return opt(name).toString().toDoubleOrNull()?.toLong()
    }
}
