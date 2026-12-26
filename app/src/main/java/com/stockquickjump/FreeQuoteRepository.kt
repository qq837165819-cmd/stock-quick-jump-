package com.stockquickjump

import android.content.Context
import android.os.Handler
import android.os.Looper
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

data class FreeBookLevel(val level: Int, val price: Double, val quantity: Double)

data class FreeQuoteSnapshot(
    val source: String,
    val updatedAt: String,
    val lastPrice: Double?,
    val limitUpPrice: Double?,
    val bids: List<FreeBookLevel>,
    val asks: List<FreeBookLevel>,
    val bidTotal: Double,
    val askTotal: Double,
    val isSealed: Boolean,
    val sealQuantity: Double,
    val sealChangePercent: Double?,
    val error: String? = null
)

object FreeQuoteRepository {
    private const val INTERVAL_MS = 5_000L
    private const val UT = "fa5fd1943c7b386f172d6893dbfba10b"
    private val main = Handler(Looper.getMainLooper())
    private val executor = Executors.newSingleThreadExecutor()
    private val inFlight = AtomicBoolean(false)
    @Volatile private var activeCode: String? = null
    @Volatile private var callback: ((FreeQuoteSnapshot) -> Unit)? = null
    private var previousSealQuantity = 0.0

    private val pollRunnable = object : Runnable {
        override fun run() {
            val code = activeCode ?: return
            if (!inFlight.compareAndSet(false, true)) {
                main.postDelayed(this, INTERVAL_MS)
                return
            }
            executor.execute {
                val result = runCatching { fetch(code) }.getOrElse { error ->
                    FreeQuoteSnapshot(
                        source = "东方财富公开行情",
                        updatedAt = nowText(),
                        lastPrice = null,
                        limitUpPrice = null,
                        bids = emptyList(),
                        asks = emptyList(),
                        bidTotal = 0.0,
                        askTotal = 0.0,
                        isSealed = false,
                        sealQuantity = 0.0,
                        sealChangePercent = null,
                        error = error.message ?: "请求失败"
                    )
                }
                inFlight.set(false)
                main.post {
                    if (activeCode == code) callback?.invoke(result)
                }
                if (activeCode == code) main.postDelayed(this, INTERVAL_MS)
            }
        }
    }

    fun start(context: Context, stockCode: String, onUpdate: (FreeQuoteSnapshot) -> Unit) {
        stop()
        activeCode = stockCode.filter { it.isDigit() }
        callback = onUpdate
        previousSealQuantity = 0.0
        main.post(pollRunnable)
    }

    fun stop() {
        activeCode = null
        callback = null
        previousSealQuantity = 0.0
        main.removeCallbacks(pollRunnable)
    }

    private fun fetch(code: String): FreeQuoteSnapshot {
        val market = when {
            code.startsWith("6") -> "1"
            code.startsWith("4") || code.startsWith("8") || code.startsWith("92") -> "0.899"
            else -> "0"
        }
        val secid = "$market.$code"
        val fields = "f43,f51,f52,f57,f58,f60,f170," +
            "f39,f40,f37,f38,f35,f36,f33,f34,f31,f32," +
            "f19,f20,f17,f18,f15,f16,f13,f14,f11,f12"
        val hosts = listOf("push2.eastmoney.com", "82.push2.eastmoney.com", "91.push2.eastmoney.com")
        var lastError: Throwable? = null
        for (host in hosts) {
            var connection: HttpURLConnection? = null
            try {
                val url = URL("https://$host/api/qt/stock/get?secid=$secid&fields=$fields&fltt=2&invt=2&ut=$UT&_=${System.currentTimeMillis()}")
                connection = (url.openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 4500
                    readTimeout = 4500
                    setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/120 Mobile Safari/537.36")
                    setRequestProperty("Referer", "https://quote.eastmoney.com/")
                }
                val body = connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                val root = JSONObject(body)
                val data = root.optJSONObject("data") ?: throw IllegalStateException("接口未返回行情数据")
                fun number(key: String): Double {
                    val value = data.opt(key)
                    return when (value) {
                        is Number -> value.toDouble()
                        is String -> value.toDoubleOrNull() ?: 0.0
                        else -> 0.0
                    }
                }
                fun level(index: Int, priceField: String, qtyField: String) =
                    FreeBookLevel(index, number(priceField), number(qtyField))

                val bids = listOf(
                    level(1, "f19", "f20"), level(2, "f17", "f18"),
                    level(3, "f15", "f16"), level(4, "f13", "f14"),
                    level(5, "f11", "f12")
                ).filter { it.price > 0.0 && it.quantity > 0.0 }
                val asks = listOf(
                    level(1, "f39", "f40"), level(2, "f37", "f38"),
                    level(3, "f35", "f36"), level(4, "f33", "f34"),
                    level(5, "f31", "f32")
                ).filter { it.price > 0.0 && it.quantity > 0.0 }
                val lastPrice = number("f43").takeIf { it > 0.0 }
                val limitUp = number("f51").takeIf { it > 0.0 }
                val bid1 = bids.firstOrNull()
                val isBoardSealed = lastPrice != null && limitUp != null && bid1 != null &&
                    lastPrice >= limitUp - 0.011 && bid1.price >= limitUp - 0.011
                val sealQty = if (isBoardSealed) bid1?.quantity ?: 0.0 else 0.0
                val change = if (previousSealQuantity > 0.0) {
                    ((sealQty - previousSealQuantity) / previousSealQuantity) * 100.0
                } else null
                previousSealQuantity = sealQty
                return FreeQuoteSnapshot(
                    source = "东方财富公开五档",
                    updatedAt = nowText(),
                    lastPrice = lastPrice,
                    limitUpPrice = limitUp,
                    bids = bids,
                    asks = asks,
                    bidTotal = bids.sumOf { it.quantity },
                    askTotal = asks.sumOf { it.quantity },
                    isSealed = isBoardSealed,
                    sealQuantity = sealQty,
                    sealChangePercent = change
                )
            } catch (error: Throwable) {
                lastError = error
            } finally {
                connection?.disconnect()
            }
        }
        throw IllegalStateException(lastError?.message ?: "行情接口暂不可用")
    }

    private fun nowText(): String =
        SimpleDateFormat("HH:mm:ss", Locale.CHINA).format(Date())
}
