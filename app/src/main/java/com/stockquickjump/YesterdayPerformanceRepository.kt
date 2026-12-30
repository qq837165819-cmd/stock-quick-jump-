package com.stockquickjump

import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

data class YesterdayPerformanceStock(
    val stock: LadderStock,
    val changePct: Double?,
    val lastPrice: Double?,
    val limitUp: Boolean,
    val limitDown: Boolean
) {
    val status: String get() = when {
        limitUp -> "今日继续涨停"
        limitDown -> "今日跌停"
        changePct != null && changePct <= -5.0 -> "大幅走低"
        changePct != null && changePct >= 5.0 -> "明显走强"
        changePct != null -> "正常波动"
        else -> "行情暂缺"
    }
}

data class StockSectorMembership(
    val names: List<String>,
    val memberCodes: Set<String>
)

data class YesterdayPerformanceSnapshot(
    val dateLabel: String,
    val updatedAt: String,
    val stocks: List<YesterdayPerformanceStock>,
    val source: String = "看盘吧昨日涨停名单 + 东方财富免费实时行情"
)

object YesterdayPerformanceRepository {
    private data class CachedSectorMembership(
        val fetchedAt: Long,
        val value: StockSectorMembership
    )
    private data class BoardRef(val code: String, val name: String)

    private val membershipCache = ConcurrentHashMap<String, CachedSectorMembership>()
    private val membershipExecutor = Executors.newFixedThreadPool(4)
    private val executor = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private val codePattern = Regex("(?<!\\d)(\\d{6})(?!\\d)")
    private val boardPattern = Regex("(?:\\d+天)?(\\d+)板")
    @Volatile private var cachedStocks: List<LadderStock> = emptyList()
    @Volatile private var cachedDate: String = ""
    @Volatile private var poolFetchedAt: Long = 0L

    fun loadStockSectors(code: String, callback: (StockSectorMembership?) -> Unit) {
        executor.execute {
            val result = runCatching { fetchStockSectors(code) }.getOrNull()
            main.post { callback(result) }
        }
    }

    private fun fetchStockSectors(rawCode: String): StockSectorMembership? {
        val code = rawCode.filter { it.isDigit() }.takeLast(6)
        if (!code.matches(Regex("\\d{6}"))) return null

        val cached = membershipCache[code]
        if (cached != null && System.currentTimeMillis() - cached.fetchedAt < 6 * 60 * 60 * 1000L) {
            return cached.value
        }

        val market = if (code.startsWith("6") || code.startsWith("9")) "1" else "0"
        val secid = "$market.$code"
        val ut = "fa5fd1943c7b386f172d6893dbfba10b"

        // 按股票代码读取其所属行业/概念板块，而不是从当天涨停名单反推。
        val membershipRoot = requestJson(
            "https://push2.eastmoney.com/api/qt/slist/get?secid=$secid&fields=f12,f14&spt=3&ut=$ut&_=${System.currentTimeMillis()}"
        )
        val membershipData = membershipRoot?.optJSONObject("data")
        val rawDiff = membershipData?.opt("diff")
        val rawRows = when (rawDiff) {
            is JSONArray -> (0 until rawDiff.length()).mapNotNull { rawDiff.optJSONObject(it) }
            is JSONObject -> {
                val rows = mutableListOf<JSONObject>()
                val keys = rawDiff.keys()
                while (keys.hasNext()) rows.add(rawDiff.optJSONObject(keys.next()) ?: continue)
                rows
            }
            else -> emptyList()
        }

        val boards = rawRows.mapNotNull { row ->
            val boardCode = row.optString("f12", "").trim()
            val boardName = row.optString("f14", "").trim()
            if (boardCode.startsWith("BK") && boardName.isNotBlank()) BoardRef(boardCode, boardName) else null
        }.distinctBy { it.code }

        // 行业名称作为板块名称匹配的兜底；板块成分股代码则用于精准匹配。
        val stockInfo = requestJson(
            "https://push2.eastmoney.com/api/qt/stock/get?secid=$secid&fields=f57,f58,f127&ut=$ut&_=${System.currentTimeMillis()}"
        )?.optJSONObject("data")
        val industry = stockInfo?.optString("f127", "")?.trim().orEmpty()
        val names = (listOf(industry) + boards.map { it.name })
            .filter { it.isNotBlank() && it != "--" }
            .distinct()

        val memberCodes = ConcurrentHashMap.newKeySet<String>()
        // 成分股查询并发执行，避免逐个板块串行等待；最多检查前12个关联板块。
        val jobs = boards.take(12).map { board ->
            membershipExecutor.submit<Set<String>> { fetchBoardMemberCodes(board.code) }
        }
        jobs.forEach { job ->
            runCatching { job.get(8, TimeUnit.SECONDS) }.getOrNull()?.let { memberCodes.addAll(it) }
        }

        if (names.isEmpty() && memberCodes.isEmpty()) return null
        val result = StockSectorMembership(names, memberCodes.toSet())
        membershipCache[code] = CachedSectorMembership(System.currentTimeMillis(), result)
        return result
    }

    private fun fetchBoardMemberCodes(boardCode: String): Set<String> {
        val fs = URLEncoder.encode("b:$boardCode+f:!50", "UTF-8")
        val root = requestJson(
            "https://push2.eastmoney.com/api/qt/clist/get?pn=1&pz=2000&po=1&np=1&fltt=2&invt=2&fid=f3&fs=$fs&fields=f12,f14&_=${System.currentTimeMillis()}"
        ) ?: return emptySet()
        val rawDiff = root.optJSONObject("data")?.opt("diff")
        val rows = when (rawDiff) {
            is JSONArray -> (0 until rawDiff.length()).mapNotNull { rawDiff.optJSONObject(it) }
            is JSONObject -> {
                val list = mutableListOf<JSONObject>()
                val keys = rawDiff.keys()
                while (keys.hasNext()) list.add(rawDiff.optJSONObject(keys.next()) ?: continue)
                list
            }
            else -> emptyList()
        }
        return rows.mapNotNull { row ->
            row.optString("f12", "").trim().takeIf { it.matches(Regex("\\d{6}")) }
        }.toSet()
    }

    fun load(callback: (YesterdayPerformanceSnapshot?) -> Unit) {
        executor.execute {
            val result = runCatching { fetch() }.getOrNull()
            main.post { callback(result) }
        }
    }

    private fun fetch(): YesterdayPerformanceSnapshot? {
        var pool = cachedStocks
        var targetDate = cachedDate
        if (pool.isEmpty() || System.currentTimeMillis() - poolFetchedAt >= 60_000L) {
            val landing = requestHtml("https://www.kanpanba.com/limit") ?: return null
            val landingDoc = Jsoup.parse(landing)
            val today = SimpleDateFormat("yyyy-MM-dd", Locale.CHINA).format(Date())
            val pageDate = extractDate(landingDoc.text())
            targetDate = if (pageDate != null && pageDate >= today) {
                val previous = landingDoc.select("a[href]").mapNotNull { a ->
                    Regex("/limit/(20\\d{2}-\\d{2}-\\d{2})").find(a.attr("href"))?.groupValues?.get(1)
                }.filter { it < today }.maxOrNull()
                previous ?: pageDate
            } else {
                pageDate ?: today
            }
            val html = if (pageDate == targetDate) landing else requestHtml("https://www.kanpanba.com/limit/$targetDate")
                ?: return null
            pool = parseStocks(Jsoup.parse(html))
            if (pool.isEmpty()) return null
            cachedStocks = pool
            cachedDate = targetDate
            poolFetchedAt = System.currentTimeMillis()
        }
        val quotes = fetchBatchQuotes(pool.map { it.code }.distinct())
        val rows = pool.map { stock ->
            val quote = quotes[stock.code]
            val pct = quote?.first
            val threshold = limitThreshold(stock.code, stock.name)
            YesterdayPerformanceStock(
                stock = stock,
                changePct = pct,
                lastPrice = quote?.second,
                limitUp = pct != null && pct >= threshold,
                limitDown = pct != null && pct <= -threshold
            )
        }
        return YesterdayPerformanceSnapshot(
            dateLabel = targetDate,
            updatedAt = SimpleDateFormat("HH:mm:ss", Locale.CHINA).format(Date()),
            stocks = rows
        )
    }

    private fun parseStocks(doc: org.jsoup.nodes.Document): List<LadderStock> {
        val result = linkedMapOf<String, LadderStock>()
        var sector = "其他"
        var order = 0
        // 看盘吧页面曾使用 table/tr；新版页面可能改为 div/li 卡片。
        // 保留标题顺序以便每只股票仍归入它上方的题材板块。
        val elements = doc.select("h1,h2,h3,h4,tr,li,article,[class*=stock-row],[class*=stock-item],[class*=limit-item],div")
        for (element in elements) {
            val tag = element.tagName()
            if (tag in setOf("h1", "h2", "h3", "h4")) {
                val heading = element.text().trim()
                if (heading.isNotBlank() && heading.length <= 28 &&
                    !heading.contains("涨停板复盘") && !heading.contains("往日涨停")) sector = heading
                continue
            }
            val line = element.text().replace(Regex("\\s+"), " ").trim()
            // 忽略包含整组股票的外层容器，只解析单只股票所在的短行/卡片。
            if (line.length > 220) continue
            val code = codePattern.find(line)?.groupValues?.getOrNull(1) ?: continue
            if (result.containsKey(code)) continue
            if (!line.contains("板") && !line.contains("封板") && !line.contains("炸板")) continue
            val name = element.select("a").firstOrNull { a ->
                a.text().isNotBlank() && !codePattern.containsMatchIn(a.text())
            }?.text()?.trim()?.takeIf { it.isNotBlank() }
                ?: line.substringBefore(code).trim().takeIf { it.isNotBlank() } ?: continue
            val boards = boardPattern.find(line)?.groupValues?.getOrNull(1)?.toIntOrNull()
                ?: if (line.contains("首板")) 1 else 0
            val status = when {
                line.contains("炸板") || line.contains("冲击失败") -> "炸板"
                line.contains("封板") -> "封板"
                else -> "观察"
            }
            result[code] = LadderStock(name, code, sector, boards, status, null, line, order++)
        }
        return result.values.toList()
    }

    private fun fetchBatchQuotes(codes: List<String>): Map<String, Pair<Double, Double?>> {
        val result = mutableMapOf<String, Pair<Double, Double?>>()
        for (chunk in codes.chunked(80)) {
            val secids = chunk.joinToString(",") { code ->
                val market = if (code.startsWith("6") || code.startsWith("9")) "1" else "0"
                "$market.$code"
            }
            val fields = "f2,f3,f12,f14"
            val url = "https://push2.eastmoney.com/api/qt/ulist.np/get?fltt=2&invt=2&fields=$fields&secids=" +
                URLEncoder.encode(secids, "UTF-8").replace("%2C", ",") +
                "&_=" + System.currentTimeMillis()
            val root = requestJson(url) ?: continue
            val data = root.optJSONObject("data") ?: continue
            val diff = data.opt("diff")
            val items = when (diff) {
                is JSONArray -> (0 until diff.length()).mapNotNull { diff.optJSONObject(it) }
                is JSONObject -> {
                    val list = mutableListOf<JSONObject>()
                    val keys = diff.keys()
                    while (keys.hasNext()) list.add(diff.optJSONObject(keys.next()) ?: continue)
                    list
                }
                else -> emptyList()
            }
            for (item in items) {
                val code = item.optString("f12", "")
                val pct = item.optDouble("f3", Double.NaN)
                val price = item.optDouble("f2", Double.NaN)
                if (code.isNotBlank() && !pct.isNaN()) {
                    result[code] = pct to price.takeIf { !it.isNaN() && it > 0.0 }
                }
            }
        }
        return result
    }

    private fun limitThreshold(code: String, name: String): Double {
        if (name.contains("ST", ignoreCase = true)) return 4.8
        return when {
            code.startsWith("300") || code.startsWith("301") ||
                code.startsWith("688") || code.startsWith("689") -> 19.8
            code.startsWith("4") || code.startsWith("8") || code.startsWith("92") -> 29.8
            else -> 9.8
        }
    }

    private fun extractDate(text: String): String? {
        val cn = Regex("(20\\d{2})年(\\d{1,2})月(\\d{1,2})日").find(text)
        if (cn != null) return "%04d-%02d-%02d".format(
            Locale.CHINA, cn.groupValues[1].toInt(), cn.groupValues[2].toInt(), cn.groupValues[3].toInt()
        )
        return Regex("20\\d{2}-\\d{2}-\\d{2}").find(text)?.value
    }

    private fun requestHtml(address: String): String? {
        val connection = (URL(address).openConnection() as HttpURLConnection).apply {
            connectTimeout = 10000
            readTimeout = 15000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/131.0 Mobile Safari/537.36")
            setRequestProperty("Accept-Language", "zh-CN,zh;q=0.9")
            setRequestProperty("Referer", "https://www.kanpanba.com/")
        }
        return try {
            if (connection.responseCode !in 200..299) null
            else connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } finally { connection.disconnect() }
    }

    private fun requestJson(address: String): JSONObject? {
        val connection = (URL(address).openConnection() as HttpURLConnection).apply {
            connectTimeout = 5000
            readTimeout = 7000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/131.0 Mobile Safari/537.36")
            setRequestProperty("Referer", "https://quote.eastmoney.com/")
            setRequestProperty("Accept", "application/json,text/plain,*/*")
        }
        return try {
            if (connection.responseCode !in 200..299) return null
            JSONObject(connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() })
        } finally { connection.disconnect() }
    }
}
