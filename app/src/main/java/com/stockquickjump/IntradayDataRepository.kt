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

data class IntradayPoint(val price: Float, val average: Float)

object IntradayDataRepository {
    private val executor = Executors.newFixedThreadPool(2)

    fun load(code: String, callback: (List<IntradayPoint>) -> Unit) {
        executor.execute {
            val points = runCatching {
                val market = when {
                    code.startsWith("6") || code.startsWith("9") -> "1"
                    else -> "0"
                }
                val address = "https://push2.eastmoney.com/api/qt/stock/trends2/get?secid=$market.$code&fields1=f1,f2,f3,f4,f5,f6&fields2=f51,f52,f53,f54,f55,f56,f57,f58&ndays=1"
                val connection = (URL(address).openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 7000
                    readTimeout = 9000
                    setRequestProperty("User-Agent", "Mozilla/5.0")
                    setRequestProperty("Referer", "https://quote.eastmoney.com/")
                }
                try {
                    if (connection.responseCode !in 200..299) emptyList()
                    else {
                        val raw = connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                        val data = JSONObject(raw).optJSONObject("data")
                        val trends = data?.optJSONArray("trends")
                        val result = mutableListOf<IntradayPoint>()
                        if (trends != null) for (i in 0 until trends.length()) {
                            val cols = trends.optString(i).split(",")
                            val price = cols.getOrNull(1)?.toFloatOrNull()
                            val average = cols.getOrNull(2)?.toFloatOrNull()
                            if (price != null && average != null && price > 0f) result.add(IntradayPoint(price, average))
                        }
                        result
                    }
                } finally { connection.disconnect() }
            }.getOrDefault(emptyList())
            android.os.Handler(android.os.Looper.getMainLooper()).post { callback(points) }
        }
    }
}

class IntradayChartView(context: Context) : View(context) {
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = android.graphics.Color.rgb(75, 170, 245)
        strokeWidth = 2.2f
        style = Paint.Style.STROKE
    }
    private val avgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = android.graphics.Color.rgb(245, 190, 80)
        strokeWidth = 1.5f
        style = Paint.Style.STROKE
    }
    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = android.graphics.Color.argb(75, 180, 195, 215)
        strokeWidth = 1f
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = android.graphics.Color.LTGRAY
        textSize = 10f * resources.displayMetrics.density
    }
    private var points: List<IntradayPoint> = emptyList()

    fun setPoints(value: List<IntradayPoint>) {
        points = value
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val left = 8f * resources.displayMetrics.density
        val right = width - left
        val top = 7f * resources.displayMetrics.density
        val bottom = height - 5f * resources.displayMetrics.density
        for (i in 0..2) {
            val y = top + (bottom - top) * i / 2f
            canvas.drawLine(left, y, right, y, gridPaint)
        }
        if (points.size < 2) {
            canvas.drawText(if (points.isEmpty()) "分时数据暂不可用" else "分时加载中", left, height / 2f, textPaint)
            return
        }
        val low = points.minOf { minOf(it.price, it.average) }
        val high = points.maxOf { maxOf(it.price, it.average) }
        val pad = ((high - low) * 0.12f).coerceAtLeast(0.01f)
        val minValue = low - pad
        val maxValue = high + pad
        val range = (maxValue - minValue).coerceAtLeast(0.01f)
        fun x(i: Int) = left + (right - left) * i / (points.size - 1).toFloat()
        fun y(v: Float) = bottom - (v - minValue) / range * (bottom - top)
        val pricePath = Path()
        val averagePath = Path()
        points.forEachIndexed { i, point ->
            if (i == 0) {
                pricePath.moveTo(x(i), y(point.price))
                averagePath.moveTo(x(i), y(point.average))
            } else {
                pricePath.lineTo(x(i), y(point.price))
                averagePath.lineTo(x(i), y(point.average))
            }
        }
        canvas.drawPath(averagePath, avgPaint)
        canvas.drawPath(pricePath, linePaint)
        val last = points.last()
        canvas.drawText(String.format(java.util.Locale.CHINA, "%.2f", last.price), left, height - 1f, textPaint)
    }
}
