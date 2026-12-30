package com.stockquickjump

import android.content.Context
import android.os.SystemClock
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

/**
 * Full-market A-share directory.
 * Downloads the current list from Eastmoney and keeps a local cache for offline lookups.
 */
object StockResolver {
    @Volatile private var stocks: Map<String, String> = linkedMapOf(
        "中重科技" to "603135", "华亚智能" to "003043", "汉钟精机" to "002158", "中际旭创" to "300308",
        "深南电路" to "002916", "新易盛" to "300502", "胜宏科技" to "300476",
        "东山精密" to "002384", "启明星辰" to "002439", "北方华创" to "002371",
        "瑞芯微" to "603893", "天齐锂业" to "002466", "中矿资源" to "002738",
        "永兴材料" to "002756", "恒宝股份" to "002104", "楚天龙" to "003040",
        "珂玛科技" to "301611", "东方嘉盛" to "002889"
    )
    private val executor = Executors.newSingleThreadExecutor()
    @Volatile private var refreshing = false

    fun initialize(context: Context) {
        val app = context.applicationContext
        loadCache(app)
        val prefs = app.getSharedPreferences("stock_directory", Context.MODE_PRIVATE)
        val lastSync = prefs.getLong("last_sync", 0L)
        if (System.currentTimeMillis() - lastSync > 6 * 60 * 60 * 1000L) refresh(app)
    }

    fun refresh(context: Context, force: Boolean = false) {
        val app = context.applicationContext
        if (refreshing) return
        val prefs = app.getSharedPreferences("stock_directory", Context.MODE_PRIVATE)
        if (!force && System.currentTimeMillis() - prefs.getLong("last_sync", 0L) < 6 * 60 * 60 * 1000L) return
        refreshing = true
        executor.execute {
            try {
                val fresh = LinkedHashMap<String, String>()
                val pageSize = 5000
                val markets = "m:0+t:6,m:0+t:80,m:1+t:2,m:1+t:23,m:2+t:81"
                var page = 1
                while (page <= 3) {
                    val url = URL("https://push2.eastmoney.com/api/qt/clist/get?pn=$page&pz=$pageSize&po=1&np=1&fltt=2&invt=2&fid=f3&fs=$markets&fields=f12,f14")
                    val conn = (url.openConnection() as HttpURLConnection).apply {
                        requestMethod = "GET"
                        connectTimeout = 8000
                        readTimeout = 10000
                        setRequestProperty("User-Agent", "Mozilla/5.0 StockQuickJump")
                    }
                    val body = try {
                        conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                    } finally { conn.disconnect() }
                    val data = JSONObject(body).optJSONObject("data") ?: break
                    val rows = data.optJSONArray("diff") ?: break
                    if (rows.length() == 0) break
                    for (i in 0 until rows.length()) {
                        val row = rows.optJSONObject(i) ?: continue
                        val code = row.optString("f12").trim()
                        val name = row.optString("f14").trim()
                        if (code.matches(Regex("\\d{6}")) && name.isNotBlank() &&
                            name != "--" && !name.contains("退")) {
                            fresh[name] = code
                        }
                    }
                    val total = data.optInt("total", rows.length())
                    if (page * pageSize >= total || rows.length() < pageSize) break
                    page++
                }
                if (fresh.isNotEmpty()) {
                    val array = JSONArray()
                    fresh.forEach { (name, code) ->
                        array.put(JSONObject().put("name", name).put("code", code))
                    }
                    prefs.edit().putString("items", array.toString())
                        .putLong("last_sync", System.currentTimeMillis()).apply()
                    stocks = fresh + stocks.filterKeys { it !in fresh.keys }
                }
            } catch (_: Exception) {
                // Keep the previous cached directory and fallback entries on network failure.
            } finally {
                refreshing = false
            }
        }
    }

    private fun loadCache(context: Context) {
        val raw = context.getSharedPreferences("stock_directory", Context.MODE_PRIVATE)
            .getString("items", null) ?: return
        try {
            val array = JSONArray(raw)
            val loaded = LinkedHashMap<String, String>()
            for (i in 0 until array.length()) {
                val item = array.optJSONObject(i) ?: continue
                val name = item.optString("name").trim()
                val code = item.optString("code").trim()
                if (name.isNotBlank() && code.matches(Regex("\\d{6}"))) loaded[name] = code
            }
            if (loaded.isNotEmpty()) stocks = loaded + stocks.filterKeys { it !in loaded.keys }
        } catch (_: Exception) { }
    }

    fun resolve(input: String): Pair<String, String>? {
        val s = input.replace('\u3000', ' ').trim()
        val code = Regex("(?<!\\d)(\\d{6})(?!\\d)").find(s)?.groupValues?.get(1)
        // Prefer the known directory name when it matches the code.
        val nameHit = stocks.entries.sortedByDescending { it.key.length }
            .firstOrNull { s.contains(it.key) }
        if (code != null) {
            if (nameHit != null && nameHit.value == code) return nameHit.key to code
            val cachedName = stocks.entries.firstOrNull { it.value == code }?.key
            if (cachedName != null) return cachedName to code
            // The stock directory may fail to refresh. OCR can still read the
            // company name directly from Tonghuashun's title (e.g. 新炬网络\n605398).
            val titleText = s.replace(code, " ")
            val rawName = Regex("[\\u4e00-\\u9fff]{2,12}")
                .findAll(titleText)
                .map { it.value }
                .firstOrNull { it !in setOf("深股通", "沪股通", "融资融券", "自选股", "Level", "行情") }
            if (!rawName.isNullOrBlank()) return rawName to code
            if (nameHit != null) return nameHit.key to code
            return "股票 $code" to code
        }
        return nameHit?.let { it.key to it.value }
    }

    fun stockCount(): Int = stocks.size
}
