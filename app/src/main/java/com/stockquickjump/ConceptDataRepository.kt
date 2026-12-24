package com.stockquickjump

import org.jsoup.Jsoup
import java.net.HttpURLConnection
import java.net.URL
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

    fun load(code: String, callback: (StockConceptResult?) -> Unit) {
        executor.execute {
            val result = try { fetch(code) } catch (_: Exception) { null }
            android.os.Handler(android.os.Looper.getMainLooper()).post { callback(result) }
        }
    }

    private fun fetch(code: String): StockConceptResult? {
        val conn = (URL("https://www.kanpanba.com/limit").openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 8000
            readTimeout = 10000
            setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/120 Mobile Safari/537.36")
            setRequestProperty("Accept", "text/html,application/xhtml+xml")
        }
        val html = try {
            conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } finally { conn.disconnect() }

        val doc = Jsoup.parse(html)
        val allConcepts = mutableListOf<ConceptStat>()
        var currentName: String? = null
        var currentRows = mutableListOf<String>()

        fun flush() {
            val name = currentName ?: return
            if (currentRows.isEmpty()) return
            var sealed = 0
            var broken = 0
            var maxBoard = 0
            val ladder = linkedMapOf<Int, Int>()
            for (row in currentRows) {
                val board = boardPattern.find(row)?.groupValues?.getOrNull(1)?.toIntOrNull()
                    ?: if (row.contains("首板")) 1 else 0
                if (row.contains("炸板")) {
                    broken++
                } else if (row.contains("封板")) {
                    sealed++
                    if (board > 0) ladder[board] = (ladder[board] ?: 0) + 1
                    if (board > maxBoard) maxBoard = board
                }
            }
            allConcepts.add(ConceptStat(name, sealed, broken, maxBoard, ladder))
        }

        // The source page groups stock rows under concept headings. Keep the
        // parser tolerant of markup changes by reading heading and table-row text.
        for (element in doc.select("h2,h3,h4,tr")) {
            if (element.tagName() in setOf("h2", "h3", "h4")) {
                flush()
                currentRows = mutableListOf()
                val heading = element.text().replace("\\s+".toRegex(), " ").trim()
                val match = Regex("^(.+?)\\s+\\d+\\s*只$").find(heading)
                currentName = match?.groupValues?.get(1)?.trim()
            } else {
                val row = element.text().replace("\\s+".toRegex(), " ").trim()
                if (codePattern.containsMatchIn(row) && (row.contains("封板") || row.contains("炸板"))) {
                    currentRows.add(row)
                }
            }
        }
        flush()

        if (allConcepts.isEmpty()) return null
        allConcepts.forEach { stat ->
            stat.rank = 1 + allConcepts.count { it.sealed > stat.sealed }
        }
        val matches = allConcepts.filter { stat ->
            // Find the requested code in the source table belonging to this concept.
            val section = doc.select("h2,h3,h4").firstOrNull {
                val heading = it.text().replace("\\s+".toRegex(), " ").trim()
                heading.startsWith(stat.name) && heading.contains("只")
            } ?: return@filter false
            var node = section.nextElementSibling()
            var found = false
            while (node != null && node.tagName() !in setOf("h2", "h3", "h4")) {
                if (node.select("tr").any { tr -> codePattern.find(tr.text())?.groupValues?.get(1) == code }) {
                    found = true
                    break
                }
                node = node.nextElementSibling()
            }
            found
        }
        if (matches.isEmpty()) return null

        val date = Regex("(20\\d{2}年\\d{1,2}月\\d{1,2}日)").find(doc.text())?.groupValues?.get(1)
            ?: "当日"
        val stockName = doc.select("tr").firstOrNull { codePattern.find(it.text())?.groupValues?.get(1) == code }
            ?.select("td")?.firstOrNull()?.text()?.trim().orEmpty().ifBlank { "股票 $code" }
        return StockConceptResult(stockName, code, date, matches, java.text.SimpleDateFormat("HH:mm", java.util.Locale.CHINA).format(java.util.Date()))
    }
}
