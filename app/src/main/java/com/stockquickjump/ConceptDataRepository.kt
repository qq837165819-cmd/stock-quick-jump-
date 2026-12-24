package com.stockquickjump

import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

data class ConceptStat(
    val name: String,
    val sealed: Int,
    val broken: Int,
    val maxBoard: Int,
    val ladder: Map<Int, Int>
) {
    var rank: Int = 0
}

data class StockConceptResult(
    val stockName: String,
    val code: String,
    val dateLabel: String,
    val concepts: List<ConceptStat>,
    val updatedAt: String
)

object ConceptDataRepository {
    private val executor = Executors.newSingleThreadExecutor()
    private val codePattern = Regex("(?<!\\d)(\\d{6})(?!\\d)")
    private val boardPattern = Regex("(?:\\d+天)?(\\d+)板")
    private val sectionCountPattern = Regex("^(.+?)\\s+\\d+\\s*只$")
    private val statusPattern = Regex("封板|炸板|涨停")

    private data class SectionData(
        val codes: LinkedHashSet<String> = linkedSetOf(),
        val rows: LinkedHashMap<String, String> = linkedMapOf()
    )

    fun load(code: String, callback: (StockConceptResult?) -> Unit) {
        executor.execute {
            val result = try { fetch(code) } catch (_: Exception) { null }
            android.os.Handler(android.os.Looper.getMainLooper()).post { callback(result) }
        }
    }

    private fun fetch(code: String): StockConceptResult? {
        val conn = (URL("https://www.kanpanba.com/limit").openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 12000
            readTimeout = 15000
            instanceFollowRedirects = true
            setRequestProperty(
                "User-Agent",
                "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/120 Mobile Safari/537.36"
            )
            setRequestProperty("Accept", "text/html,application/xhtml+xml")
            setRequestProperty("Accept-Language", "zh-CN,zh;q=0.9")
        }
        val html = try {
            if (conn.responseCode !in 200..299) return null
            conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } finally {
            conn.disconnect()
        }

        val doc = Jsoup.parse(html)
        val sections = linkedMapOf<String, SectionData>()
        var currentSection: String? = null
        val allElements = doc.getAllElements()

        fun normalizedText(element: Element): String =
            element.text().replace("\\s+".toRegex(), " ").trim()

        fun containsStockRecord(element: Element): Boolean {
            val text = normalizedText(element)
            if (!codePattern.containsMatchIn(text) || !statusPattern.containsMatchIn(text)) return false
            // Keep the smallest DOM node that still contains both the stock code
            // and its status. Descendant checks avoid selecting a whole table/card.
            return element.children().none { containsStockRecord(it) }
        }

        for (element in allElements) {
            val rowText = normalizedText(element)
            val isHeadingTag = element.tagName() in setOf("h1", "h2", "h3", "h4")
            val parsedSection = sectionCountPattern.find(rowText)?.groupValues?.getOrNull(1)?.trim()
            if (isHeadingTag || parsedSection != null) {
                if (!parsedSection.isNullOrBlank()) currentSection = parsedSection
                continue
            }

            val section = currentSection ?: continue
            if (!containsStockRecord(element)) continue
            val stockCode = codePattern.find(rowText)?.groupValues?.getOrNull(1) ?: continue
            val sectionData = sections.getOrPut(section) { SectionData() }
            // A stock is counted once per concept even if the responsive page
            // contains duplicate desktop/mobile markup.
            if (stockCode !in sectionData.codes) {
                sectionData.codes.add(stockCode)
                sectionData.rows[stockCode] = rowText
            }
        }

        if (sections.isEmpty()) return null

        val stats = sections.map { (name, data) ->
            var sealed = 0
            var broken = 0
            var maxBoard = 0
            val ladder = linkedMapOf<Int, Int>()
            data.rows.values.forEach { row ->
                val board = boardPattern.find(row)?.groupValues?.getOrNull(1)?.toIntOrNull()
                    ?: if (row.contains("首板")) 1 else 0
                when {
                    row.contains("炸板") -> broken++
                    row.contains("封板") || row.contains("涨停") -> {
                        sealed++
                        if (board > 0) ladder[board] = (ladder[board] ?: 0) + 1
                        if (board > maxBoard) maxBoard = board
                    }
                }
            }
            ConceptStat(name, sealed, broken, maxBoard, ladder)
        }

        stats.forEach { stat ->
            stat.rank = 1 + stats.count { it.sealed > stat.sealed }
        }
        val matches = stats.filter { code in (sections[it.name]?.codes ?: emptySet()) }
        if (matches.isEmpty()) return null

        val pageText = doc.text()
        val date = Regex("(20\\d{2}年\\d{1,2}月\\d{1,2}日)")
            .find(pageText)?.groupValues?.get(1) ?: "当日"
        val stockName = matches.asSequence()
            .mapNotNull { sections[it.name]?.rows?.get(code) }
            .map { row ->
                row.substringBefore(code).trim()
                    .replace(Regex("^【|】$"), "")
                    .takeIf { it.isNotBlank() }
            }
            .firstOrNull() ?: doc.select("a").firstOrNull {
                codePattern.find(it.attr("href"))?.groupValues?.getOrNull(1) == code
            }?.text()?.trim().orEmpty().ifBlank { "股票 $code" }

        return StockConceptResult(
            stockName,
            code,
            date,
            matches,
            SimpleDateFormat("HH:mm", Locale.CHINA).format(Date())
        )
    }
}
