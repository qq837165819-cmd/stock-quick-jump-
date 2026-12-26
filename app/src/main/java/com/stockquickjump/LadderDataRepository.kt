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
    val sourceUrl: String = "https://www.kanpanba.com/limit"
)

object LadderDataRepository {
    private val executor = Executors.newSingleThreadExecutor()
    private val boardPattern = Regex("(?:\\d+天)?(\\d+)板")
    private val codePattern = Regex("(?<!\\d)(\\d{6})(?!\\d)")

    fun load(callback: (LadderSnapshot?) -> Unit) {
        executor.execute {
            val result = try { fetch() } catch (_: Exception) { null }
            android.os.Handler(android.os.Looper.getMainLooper()).post { callback(result) }
        }
    }

    private fun fetch(): LadderSnapshot? {
        val connection = (URL("https://www.kanpanba.com/limit")
            .openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 12000
            readTimeout = 18000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/131.0 Mobile Safari/537.36")
            setRequestProperty("Accept-Language", "zh-CN,zh;q=0.9")
            setRequestProperty("Referer", "https://www.kanpanba.com/")
        }
        val html = try {
            if (connection.responseCode !in 200..299) return null
            connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } finally { connection.disconnect() }

        val doc = Jsoup.parse(html)
        val pageText = doc.text()
        val date = Regex("20\\d{2}年\\d{2}月\\d{2}日").find(pageText)?.value
            ?: Regex("20\\d{2}-\\d{2}-\\d{2}").find(pageText)?.value
            ?: "日期未识别"
        val rows = linkedMapOf<String, LadderStock>()
        var currentSector = "其他"
        var order = 0

        // The Kanpanba page groups stock rows under sector headings.
        for (element in doc.select("h1,h2,h3,h4,tr")) {
            if (element.tagName() != "tr") {
                val heading = element.text().trim()
                if (heading.isNotBlank() && heading.length <= 24 &&
                    !heading.contains("涨停板复盘") && !heading.contains("往日涨停")) {
                    currentSector = heading
                }
                continue
            }
            val rowText = element.text().replace(Regex("\\s+"), " ").trim()
            if (rowText.isBlank()) continue
            val code = codePattern.find(rowText)?.groupValues?.getOrNull(1) ?: continue
            val anchor = element.selectFirst("a")
            val name = anchor?.text()?.trim()?.takeIf { it.isNotBlank() }
                ?: rowText.substringBefore(code).trim().takeIf { it.isNotBlank() }
                ?: continue
            if (rows.containsKey(code)) continue
            val board = boardPattern.find(rowText)?.groupValues?.getOrNull(1)?.toIntOrNull()
                ?: if (rowText.contains("首板")) 1 else 0
            val status = when {
                rowText.contains("炸板") || rowText.contains("冲击失败") -> "炸板"
                rowText.contains("封板") -> "封板"
                else -> "观察"
            }
            rows[code] = LadderStock(
                name, code, currentSector, board, status, null, rowText, order++
            )
        }

        // Fallback for a layout that does not use table rows: inspect linked stock cards.
        if (rows.isEmpty()) {
            for (anchor in doc.select("a")) {
                val name = anchor.text().trim()
                if (name.isBlank() || name.length > 12) continue
                var card = anchor.parent()
                var detail = ""
                repeat(7) {
                    if (card != null && detail.isBlank()) {
                        val candidate = card!!.text().replace(Regex("\\s+"), " ").trim()
                        if (candidate.contains(name) && candidate.length in 8..900 &&
                            (candidate.contains("板") || candidate.contains("炸板"))) detail = candidate
                        card = card!!.parent()
                    }
                }
                val code = codePattern.find(detail)?.groupValues?.getOrNull(1) ?: continue
                if (rows.containsKey(code)) continue
                val board = boardPattern.find(detail)?.groupValues?.getOrNull(1)?.toIntOrNull()
                    ?: if (detail.contains("首板")) 1 else 0
                val status = if (detail.contains("炸板")) "炸板" else if (detail.contains("封板")) "封板" else "观察"
                rows[code] = LadderStock(name, code, "其他", board, status, null, detail, order++)
            }
        }

        val allStocks = rows.values.toList()
        if (allStocks.isEmpty()) return null
        val sectors = allStocks.groupBy { it.industry }.map { (industry, members) ->
            val ordered = members.sortedWith(compareByDescending<LadderStock> { it.boards }.thenBy { it.sourceOrder })
            val sealed = ordered.count { it.status == "封板" }
            val broken = ordered.count { it.status == "炸板" }
            SectorLadder(industry, ordered, sealed, broken, null, null, null)
        }.sortedWith(compareByDescending<SectorLadder> { it.sealed }
            .thenByDescending { it.stocks.maxOfOrNull { stock -> stock.boards } ?: 0 })

        return LadderSnapshot(
            date, java.text.SimpleDateFormat("HH:mm", java.util.Locale.CHINA).format(java.util.Date()),
            sectors, allStocks
        )
    }
}
