package com.stockquickjump

import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Calendar
import java.util.Locale
import java.util.concurrent.Executors

data class MarketPoolStock(
    val code: String,
    val name: String,
    val industry: String,
    val boards: Int,
    val changePct: Double,
    val firstSeal: String,
    val lastSeal: String,
    val sealAmountYi: Double?,
    val failedCount: Int
)

data class MarketSector(
    val name: String,
    val limitUps: Int,
    val stocks: List<MarketPoolStock>,
    val continuousLimitDowns: List<MarketPoolStock> = emptyList()
)

data class MarketSentimentSnapshot(
    val dateLabel: String,
    val updatedAt: String,
    val source: String,
    val advancing: Int?,
    val declining: Int?,
    val unchanged: Int?,
    val totalAmountYi: Double?,
    val averagePrice: Double?,
    val limitUps: Int?,
    val limitDowns: Int?,
    val brokenBoards: Int?,
    val maxBoards: Int?,
    val sealRate: Double?,
    val limitUpStocks: List<MarketPoolStock>,
    val brokenStocks: List<MarketPoolStock>,
    val limitDownStocks: List<MarketPoolStock>,
    val sectors: List<MarketSector>,
    val warnings: List<String>
)

object MarketSentimentRepository {
    private val executor = Executors.newSingleThreadExecutor()
    private const val UT = "7eea3edcaed734bea9cbfc24409ed989"
    private const val REFERER = "https://quote.eastmoney.com/ztb/"
    @Volatile private var breadthCache: Quad? = null
    @Volatile private var breadthCacheAt = 0L

    fun load(callback: (MarketSentimentSnapshot?) -> Unit) {
        executor.execute {
            val result = try { fetch() } catch (_: Exception) { null }
            Handler(Looper.getMainLooper()).post { callback(result) }
        }
    }

    private fun resolveTradingDate(): Triple<String, List<MarketPoolStock>?, Boolean> {
        val formatter = SimpleDateFormat("yyyyMMdd", Locale.CHINA)
        val calendar = Calendar.getInstance()
        var lastCandidate = formatter.format(calendar.time)
        for (offset in 0..10) {
            val day = calendar.get(Calendar.DAY_OF_WEEK)
            val candidate = formatter.format(calendar.time)
            lastCandidate = candidate
            if (day != Calendar.SATURDAY && day != Calendar.SUNDAY) {
                val pool = runCatching { fetchPool("getTopicZTPool", candidate) }.getOrNull()
                if (pool != null) return Triple(candidate, pool, offset > 0)
            }
            calendar.add(Calendar.DAY_OF_MONTH, -1)
        }
        return Triple(lastCandidate, null, true)
    }

    private fun fetch(): MarketSentimentSnapshot {
        val dateResolution = resolveTradingDate()
        val date = dateResolution.first
        val warnings = mutableListOf<String>()
        if (dateResolution.third) warnings.add("非交易日或当日无数据，已回退到最近可读取交易日")
        val ztResult = dateResolution.second
        val dtResult = runCatching { fetchPool("getTopicDTPool", date) }.getOrNull()
        val zbResult = runCatching { fetchPool("getTopicZBPool", date) }.getOrNull()
        if (ztResult == null) warnings.add("涨停池读取失败")
        if (dtResult == null) warnings.add("跌停池读取失败")
        if (zbResult == null) warnings.add("炸板池读取失败")

        val breadth = runCatching { fetchBreadth() }.getOrNull()
        if (breadth?.first == null || breadth.second == null || breadth.third == null) {
            warnings.add("全市场涨跌家数读取失败（东方财富涨跌分布接口）")
        }
        if (breadth?.fourth == null) warnings.add("全市场成交额读取失败或分页不完整")

        val zt = ztResult.orEmpty()
        val dt = dtResult.orEmpty()
        val zb = zbResult.orEmpty()
        val sealedCount = ztResult?.size
        val brokenCount = zbResult?.size
        val sealRate = if (sealedCount != null && brokenCount != null && sealedCount + brokenCount > 0) {
            sealedCount * 100.0 / (sealedCount + brokenCount)
        } else null
        val maxBoards = zt.maxOfOrNull { it.boards }?.takeIf { it > 0 }
        val sectorNames = (zt + dt.filter { it.boards >= 2 })
            .map { it.industry.trim() }
            .filter { it.isNotBlank() && it != "--" }
            .distinct()
        val sectors = sectorNames.map { name ->
            val stocks = zt.filter { it.industry == name }
                .sortedWith(compareByDescending<MarketPoolStock> { it.boards }.thenBy { it.firstSeal })
            val continuousDowns = dt.filter { it.industry == name && it.boards >= 2 }
                .sortedWith(compareByDescending<MarketPoolStock> { it.boards }.thenBy { it.name })
            MarketSector(name, stocks.size, stocks, continuousDowns)
        }.sortedWith(compareByDescending<MarketSector> { it.limitUps }
            .thenByDescending { it.continuousLimitDowns.size }
            .thenByDescending { it.stocks.maxOfOrNull { s -> s.boards } ?: 0 })

        return MarketSentimentSnapshot(
            dateLabel = "${date.substring(0,4)}-${date.substring(4,6)}-${date.substring(6,8)}",
            updatedAt = SimpleDateFormat("HH:mm:ss", Locale.CHINA).format(Date()),
            source = "东方财富涨跌停池 + 全市场行情（涨跌家数不含ST，成交额含ST）",
            advancing = breadth?.first,
            declining = breadth?.second,
            unchanged = breadth?.third,
            totalAmountYi = breadth?.fourth,
            averagePrice = breadth?.fifth,
            limitUps = sealedCount,
            limitDowns = dtResult?.size,
            brokenBoards = brokenCount,
            maxBoards = maxBoards,
            sealRate = sealRate,
            limitUpStocks = zt,
            brokenStocks = zb,
            limitDownStocks = dt,
            sectors = sectors,
            warnings = warnings
        )
    }

    private fun fetchPool(endpoint: String, date: String): List<MarketPoolStock>? {
        val url = "https://push2ex.eastmoney.com/$endpoint?ut=$UT&dpt=wz.ztzt&Pageindex=0&pagesize=200&sort=fbt:asc&date=$date"
        val root = requestJsonWithFallback(url) ?: return null
        if (root.optInt("rc", 0) != 0) return null
        val data = root.optJSONObject("data") ?: return null
        // A valid response with no pool means zero stocks, not a failed request.
        val pool = data.optJSONArray("pool") ?: return emptyList()
        val result = mutableListOf<MarketPoolStock>()
        for (i in 0 until pool.length()) {
            val item = pool.optJSONObject(i) ?: continue
            val code = item.optString("c", "")
            val name = item.optString("n", "")
            if (code.isBlank() || name.isBlank()) continue
            val zttj = item.optJSONObject("zttj")
            // The DTPool schema differs from ZTPool: continuous limit-down
            // days are in top-level "days", not "lbc" or zttj.ct.
            // Do not default missing DT values to 1.
            val boards = if (endpoint == "getTopicDTPool") {
                item.optInt("days", 0).takeIf { it > 0 } ?: 0
            } else {
                item.optInt("lbc", 0).takeIf { it > 0 }
                    ?: zttj?.optInt("ct", 0)?.takeIf { it > 0 }
                    ?: 1
            }
            result.add(MarketPoolStock(
                code = code,
                name = name,
                industry = item.optString("hybk", ""),
                boards = boards,
                changePct = item.optDouble("zdp", 0.0),
                firstSeal = formatTime(item.optString("fbt", "")),
                lastSeal = formatTime(item.optString("lbt", "")),
                sealAmountYi = item.optDouble("fund", Double.NaN).takeIf { !it.isNaN() }?.div(100000000.0),
                failedCount = item.optInt("zbc", 0)
            ))
        }
        return result
    }

    private fun fetchBreadth(): Quad {
        val now = System.currentTimeMillis()
        breadthCache?.let { cached -> if (now - breadthCacheAt < 10_000L) return cached }

        // Counts and turnover are independent: a failed turnover page must not
        // erase valid advancing/declining/unchanged counts.
        val distribution = fetchBreadthDistribution()
        val amount = fetchMarketAmountYi()
        val result = Quad(distribution?.first, distribution?.second, distribution?.third, amount, null)
        breadthCache = result
        breadthCacheAt = now
        return result
    }

    private fun fetchBreadthDistribution(): Triple<Int, Int, Int>? {
        val url = "https://push2ex.eastmoney.com/getTopicZDFenBu?ut=$UT&dpt=wz.ztzt"
        val root = requestJsonWithFallback(url) ?: return null
        if (root.optInt("rc", 0) != 0) return null
        val fenbu = root.optJSONObject("data")?.optJSONArray("fenbu") ?: return null
        var up = 0
        var down = 0
        var flat = 0
        var buckets = 0
        for (i in 0 until fenbu.length()) {
            val bucket = fenbu.optJSONObject(i) ?: continue
            val keys = bucket.keys()
            while (keys.hasNext()) {
                val key = keys.next().toIntOrNull() ?: continue
                val count = bucket.optInt(key.toString(), 0).coerceAtLeast(0)
                when { key > 0 -> up += count; key < 0 -> down += count; else -> flat += count }
                buckets++
            }
        }
        return if (buckets > 0) Triple(up, down, flat) else null
    }

    private fun fetchMarketAmountYi(): Double? {
        val fs = "m:0+t:6,m:0+t:80,m:1+t:2,m:1+t:23,m:0+t:81+s:2048"
        val rows = fetchMarketRows(fs) ?: return null
        if (rows.isEmpty()) return null
        var amount = 0.0
        var validRows = 0
        for (item in rows) {
            val code = item.optString("f12", "")
            val value = item.optDouble("f6", Double.NaN)
            val isBeijing = code.startsWith("4") || code.startsWith("8") || code.startsWith("92") ||
                code.startsWith("83") || code.startsWith("87")
            if (!isBeijing && !value.isNaN() && value >= 0.0) { amount += value; validRows++ }
        }
        return if (validRows > 0) amount / 100000000.0 else null
    }

    private fun fetchMarketRows(fs: String): List<JSONObject>? {
        val result = mutableListOf<JSONObject>()
        val encodedFs = java.net.URLEncoder.encode(fs, "UTF-8")
        var page = 1
        var total = -1
        while ((total < 0 || result.size < total) && page <= 70) {
            val url = "https://push2.eastmoney.com/api/qt/clist/get?pn=$page&pz=100&po=1&np=1&fltt=2&invt=2&fid=f3&fs=$encodedFs&fields=f12,f14,f2,f3,f6"
            val root = requestJsonWithFallback(url) ?: return null
            if (root.optInt("rc", 0) != 0) return null
            val data = root.optJSONObject("data") ?: return null
            total = data.optInt("total", -1)
            if (total < 0) return null
            val diff = data.opt("diff")
            val rows = when (diff) {
                is JSONArray -> diff
                is JSONObject -> JSONArray().also { arr ->
                    val keys = diff.keys().asSequence().toList().sortedBy { it.toIntOrNull() ?: Int.MAX_VALUE }
                    keys.forEach { key -> diff.optJSONObject(key)?.let { arr.put(it) } }
                }
                else -> JSONArray()
            }
            if (rows.length() == 0) { if (result.size < total) return null else break }
            for (i in 0 until rows.length()) rows.optJSONObject(i)?.let { result.add(it) }
            page++
        }
        // Never show a partial-market sum as the full-market turnover.
        return result.takeIf { it.isNotEmpty() && (total <= 0 || it.size >= total) }
    }

    private fun requestJsonWithFallback(address: String): JSONObject? {
        runCatching { requestJson(address) }.getOrNull()?.let { return it }
        val alternate = address.replace("https://push2.eastmoney.com/", "https://push2delay.eastmoney.com/")
        return if (alternate != address) runCatching { requestJson(alternate) }.getOrNull() else null
    }

    private data class Quad(val first: Int?, val second: Int?, val third: Int?, val fourth: Double?, val fifth: Double?)

    private fun requestJson(address: String): JSONObject? {
        val connection = (URL(address).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 5000
            readTimeout = 7000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/131.0 Mobile Safari/537.36")
            setRequestProperty("Referer", REFERER)
            setRequestProperty("Accept", "application/json,text/plain,*/*")
        }
        return try {
            if (connection.responseCode !in 200..299) return null
            val raw = connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }.trim()
            val start = raw.indexOf('{')
            val end = raw.lastIndexOf('}')
            if (start < 0 || end <= start) null else JSONObject(raw.substring(start, end + 1))
        } finally { connection.disconnect() }
    }

    private fun formatTime(raw: String): String {
        val digits = raw.filter { it.isDigit() }
        if (digits.isBlank() || digits.toLongOrNull() == 0L) return "--:--"
        val value = digits.padStart(6, '0').takeLast(6)
        return "${value.substring(0,2)}:${value.substring(2,4)}:${value.substring(4,6)}"
    }
}