package com.stockquickjump

import android.os.Handler
import android.os.Looper
import org.jsoup.Jsoup
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

data class LeguYesterdayStock(val name: String, val code: String, val industry: String, val boards: Int, val boardLabel: String, val changePct: Double, val status: String)
data class LeguYesterdaySnapshot(val dateLabel: String, val stocks: List<LeguYesterdayStock>)

object LeguYesterdayRepository {
    private val executor = Executors.newSingleThreadExecutor()
    private val codePattern = Regex("(?<!\\d)(\\d{6})(?!\\d)")
    private val pctPattern = Regex("([+-]?\\d+(?:\\.\\d+)?)%")
    private val boardPattern = Regex("(\\d+)板")\n    private val dayBoardPattern = Regex("(\\d+)天(\\d+)板")\n    private val consecutivePattern = Regex("(\\d+)连板")
    fun load(callback: (LeguYesterdaySnapshot?) -> Unit) {
        executor.execute {
            val result = runCatching { fetch() }.getOrNull()
            Handler(Looper.getMainLooper()).post { callback(result) }
        }
    }
    private fun fetch(): LeguYesterdaySnapshot? {
        val connection = (URL("https://www.legulegu.com/stockdata/limit-up-ladder").openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"; connectTimeout = 12000; readTimeout = 18000; instanceFollowRedirects = true
            setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/131.0 Mobile Safari/537.36")
            setRequestProperty("Accept-Language", "zh-CN,zh;q=0.9")
            setRequestProperty("Referer", "https://www.legulegu.com/")
        }
        val html = try {
            if (connection.responseCode !in 200..299) return null
            connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } finally { connection.disconnect() }
        val doc = Jsoup.parse(html)
        val pageText = doc.body()?.text().orEmpty()
        val date = Regex("20\\d{2}-\\d{2}-\\d{2}").find(pageText)?.value ?: "交易日未识别"
        val found = linkedMapOf<String, LeguYesterdayStock>()
        for (a in doc.select("a")) {
            val name = a.text().trim()
            if (name.isBlank() || name.length > 12) continue
            var code = codePattern.find(a.attr("href"))?.groupValues?.get(1) ?: codePattern.find(a.attr("data-code"))?.groupValues?.get(1)
            var node: org.jsoup.nodes.Element? = a
            var candidate: String? = null
            repeat(6) {
                if (node != null) {
                    val t = node!!.text().replace(Regex("\\s+"), " ").trim()
                    if (candidate == null && t.contains(name) && t.length in 8..500 && pctPattern.containsMatchIn(t)) candidate = t
                    if (code == null) code = codePattern.find(node!!.attr("href"))?.groupValues?.get(1)
                    node = node!!.parent()
                }
            }
            val detail = candidate ?: continue
            if (code == null) continue
            val dayBoard = dayBoardPattern.find(detail)
            val consecutive = consecutivePattern.find(detail)
            val board = dayBoard?.groupValues?.getOrNull(2)?.toIntOrNull()
                ?: consecutive?.groupValues?.getOrNull(1)?.toIntOrNull()
                ?: boardPattern.find(detail)?.groupValues?.getOrNull(1)?.toIntOrNull()
                ?: if (detail.contains("首板")) 1 else 0
            val boardLabel = dayBoard?.value ?: consecutive?.value
                ?: if (board == 1) "首板" else if (board >= 2) "${board}连板" else "—"
            val failed = detail.contains("冲击失败") || detail.contains("断板")
            if (board < 1 && !failed) continue
            val pct = pctPattern.findAll(detail).lastOrNull()?.groupValues?.get(1)?.toDoubleOrNull() ?: continue
            val industryNames = listOf("计算机","电力设备","轻工制造","环保","商贸零售","食品饮料","有色金属","非银金融","汽车","石油石化","建筑材料","公用事业","通信","交通运输","机械设备","医药生物","农林牧渔","家用电器","建筑装饰","电子","传媒","房地产","基础化工","纺织服饰")
            val industry = industryNames.firstOrNull { detail.contains(it) } ?: "其他"
            val status = when { failed -> "今日未晋级"; pct <= -9.5 -> "跌停"; pct <= -5.0 -> "大幅走低"; else -> "震荡" }
            found[code] = LeguYesterdayStock(name, code, industry, board, boardLabel, pct, status)
        }
        return found.values.takeIf { it.isNotEmpty() }?.let { LeguYesterdaySnapshot(date, it.toList()) }
    }
}