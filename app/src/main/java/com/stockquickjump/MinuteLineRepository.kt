package com.stockquickjump

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.view.View
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

data class MinutePoint(val price: Float, val average: Float)
data class MinuteLine(val points: List<MinutePoint>, val lastPrice: Double?, val changePct: Double?, val updatedAt: String, val error: String? = null)

object MinuteLineRepository {
    private val executor = Executors.newFixedThreadPool(3)

    fun load(code: String, callback: (MinuteLine) -> Unit) {
        executor.execute {
            val result = runCatching { fetch(code) }.getOrElse {
                MinuteLine(emptyList(), null, null, "--", it.message ?: "分时读取失败")
            }
            android.os.Handler(android.os.Looper.getMainLooper()).post { callback(result) }
        }
    }

    private fun fetch(code: String): MinuteLine {
        val market = if (code.startsWith("6")) "1" else "0"
        val address = "https://push2.eastmoney.com/api/qt/stock/trends2/get?secid=$market.$code&fields1=f1,f2,f3,f4,f5,f6,f7,f8,f9,f10,f11,f12,f13&fields2=f51,f52,f53,f54,f55,f56,f57,f58&iscr=0&ndays=1"
        val connection = (URL(address).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 5000
            readTimeout = 7000
            setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/131.0 Mobile Safari/537.36")
            setRequestProperty("Referer", "https://quote.eastmoney.com/")
        }
        val root = try {
            if (connection.responseCode !in 200..299) throw IllegalStateException("行情接口 HTTP ${connection.responseCode}")
            JSONObject(connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() })
        } finally { connection.disconnect() }
        val data = root.optJSONObject("data") ?: throw IllegalStateException("暂无分时数据")
        val rows = data.optJSONArray("trends") ?: throw IllegalStateException("分时数据为空")
        val points = mutableListOf<MinutePoint>()
        for (i in 0 until rows.length()) {
            val fields = rows.optString(i).split(",")
            if (fields.size < 3) continue
            val price = fields.getOrNull(1)?.toFloatOrNull() ?: continue
            val avg = fields.getOrNull(2)?.toFloatOrNull() ?: price
            if (price > 0f) points.add(MinutePoint(price, avg))
        }
        if (points.isEmpty()) throw IllegalStateException("分时数据为空")
        val latest = points.last().price.toDouble()
        val preClose = data.optDouble("昨收", 0.0).takeIf { it > 0.0 }
        return MinuteLine(points, latest, if (preClose != null) (latest / preClose - 1.0) * 100.0 else null,
            java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.CHINA).format(java.util.Date()))
    }
}

class MinuteSparklineView(context: Context, private val line: MinuteLine) : View(context) {
    private val pricePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = android.graphics.Color.rgb(65, 190, 135); strokeWidth = 2.5f; style = Paint.Style.STROKE }
    private val avgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = android.graphics.Color.rgb(235, 180, 75); strokeWidth = 1.8f; style = Paint.Style.STROKE }
    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = android.graphics.Color.rgb(65, 76, 91); strokeWidth = 1f }
    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val left = 8f; val right = width - 8f; val top = 8f; val bottom = height - 8f
        for (i in 0..3) {
            val y = top + (bottom - top) * i / 3f
            canvas.drawLine(left, y, right, y, gridPaint)
        }
        if (line.points.size < 2) return
        val values = line.points.flatMap { listOf(it.price, it.average) }
        val low = (values.minOrNull() ?: 0f) - 0.001f
        val high = (values.maxOrNull() ?: 1f) + 0.001f
        val span = (high - low).coerceAtLeast(0.001f)
        fun draw(selector: (MinutePoint) -> Float, paint: Paint) {
            val path = Path()
            line.points.forEachIndexed { index, point ->
                val x = left + (right - left) * index / (line.points.size - 1).toFloat()
                val y = bottom - (selector(point) - low) / span * (bottom - top)
                if (index == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            canvas.drawPath(path, paint)
        }
        draw({ it.average }, avgPaint)
        draw({ it.price }, pricePaint)
    }
}
