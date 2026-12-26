package com.stockquickjump

import org.jsoup.Jsoup
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

data class LadderStock(
    val name: String,
    val code: String,
    val industry: String,
    val boards: Int,
    val status: String,
    val marketCapYi: Double?,
    val detail: String,
    val sourceOrder: Int
)

data class SectorLadder(
    val name: String,
    val stocks: List<LadderStock>,
    val sealed: Int,
    val broken: Int,
    val advancing: Int?,
    val declining: Int?,
    val unchanged: Int?
)

data class LadderSnapshot(
    val dateLabel: String,
    val updatedAt: String,
    val sectors: List<SectorLadder>,
    val allStocks: List<LadderStock>,
    val sourceUrl: String = "https://www.legulegu.com/stockdata/limit-up-ladder"
)

object LadderDataRepository {
    private val executor = Executors.newSingleThreadExecutor()
    private val boardPattern = Regex("(?:\\d+天)?(\\d+)板")
    private val codePattern = Regex("(?<!\\d)(\\d{6})(?!\\d)")
    private val industries = listOf(
        "农林牧渔","基础化工","钢铁","有色金属","电子","家用电器","食品饮料","纺织服饰",
        "轻工制造","医药生物","公用事业","交通运输","房地产","商贸零售","社会服务",
        "银行","非银金融","综合","建筑材料","建筑装饰","电力设备","机械设备","国防军工",
        "计算机","传媒","通信","汽车","环保","美容护理","石油石化"
    )

    fun load(callback: (LadderSnapshot?) -> Unit) {
        executor.execute {
            val result = try { fetch() } catch (_: Exception) { null }
            android.os.Handler(android.os.Looper.getMainLooper()).post { callback(result) }
        }
    }

    private fun fetch(): LadderSnapshot? {
        val connection = (URL("https://www.legulegu.com/stockdata/limit-up-ladder")
            .openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 12000
            readTimeout = 18000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/131.0 Mobile Safari/537.36")
            setRequestProperty("Accept-Language", "zh-CN,zh;q=0.9")
        }
        val html = try {
            if (connection.responseCode !in 200..299) return null
            connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } finally { connection.disconnect() }

        val doc = Jsoup.parse(html)
        val date = Regex("20\\d{2}-\\d{2}-\\d{2}").find(doc.text())?.value ?: "日期未识别"
        val rows = linkedMapOf<String, LadderStock>()
        var order = 0

        // The page groups stocks by board count and exposes each stock as a link.
        // Walk upward from each stock link to the smallest useful card containing
        // its industry, board state and sector breadth figures.
        for (anchor in doc.select("a")) {
            val name = anchor.text().trim()
            if (name.isBlank() || name.length > 12) continue
            val resolved = StockResolver.resolve(name) ?: continue
            val code = resolved.second
            if (rows.containsKey(code)) continue

            var card = anchor.parent()
            var detail = ""
            repeat(6) {
                if (card != null && detail.isBlank()) {
                    val candidate = card!!.text().replace(Regex("\\s+"), " ").trim()
                    if (candidate.contains(name) && candidate.length in 12..900 &&
                        (candidate.contains("板") || candidate.contains("炸板") || candidate.contains("冲击失败"))) {
                        detail = candidate
                    }
                    card = card!!.parent()
                }
            }
            if (detail.isBlank()) continue
            val industry = industries.firstOrNull { detail.contains(it) } ?: "其他"
            val board = boardPattern.find(detail)?.groupValues?.getOrNull(1)?.toIntOrNull()
                ?: if (detail.contains("首板")) 1 else 0
            val status = when {
                detail.contains("冲击失败") -> "冲击失败"
                detail.contains("一字板") -> "一字板"
                detail.contains("封板") && detail.contains("炸板") -> "封板（曾炸）"
                detail.contains("封板") || board > 0 -> "封板"
                detail.contains("炸板") -> "炸板"
                else -> "观察"
            }
            val marketCap = Regex("总市值\\s*([0-9.]+)亿").find(detail)?.groupValues?.getOrNull(1)?.toDoubleOrNull()
            rows[code] = LadderStock(name, code, industry, board, status, marketCap, detail, order++)
        }

        // Fallback for pages whose stock cards are rendered without individually
        // addressable links: retain a valid dated snapshot but do not invent rows.
        val allStocks = rows.values.toList()
        if (allStocks.isEmpty()) return null

        val sectors = allStocks.groupBy { it.industry }.map { (industry, members) ->
            val ordered = members.sortedWith(
                compareByDescending<LadderStock> { it.boards }
                    .thenBy { it.sourceOrder }
            )
            val firstDetail = ordered.firstOrNull()?.detail.orEmpty()
            val breadth = Regex("板块\\s*(\\d+)涨\\s*[·|/]\\s*(\\d+)跌(?:\\s*[·|/]\\s*(\\d+)平)?")
                .find(firstDetail)
            val sealed = ordered.count { it.status == "封板" || it.status == "封板（曾炸）" || it.status == "一字板" }
            val broken = ordered.count { it.status == "炸板" || it.status == "冲击失败" }
            SectorLadder(
                industry, ordered, sealed, broken,
                breadth?.groupValues?.getOrNull(1)?.toIntOrNull(),
                breadth?.groupValues?.getOrNull(2)?.toIntOrNull(),
                breadth?.groupValues?.getOrNull(3)?.toIntOrNull()
            )
        }.sortedWith(compareByDescending<SectorLadder> { it.sealed }\n            .thenByDescending { it.stocks.map { s -> s.boards }.distinct().size }\n            .thenByDescending { it.stocks.maxOfOrNull { s -> s.boards } ?: 0 })

        return LadderSnapshot(date, java.text.SimpleDateFormat("HH:mm", java.util.Locale.CHINA).format(java.util.Date()), sectors, allStocks)
    }
}
