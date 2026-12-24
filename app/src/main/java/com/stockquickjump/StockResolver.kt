package com.stockquickjump

object StockResolver {
    // 当前内置常用股票表；后续接入可更新的全市场股票主数据。
    private val stocks = linkedMapOf(
        "华亚智能" to "003043", "汉钟精机" to "002158", "中际旭创" to "300308",
        "深南电路" to "002916", "新易盛" to "300502", "胜宏科技" to "300476",
        "东山精密" to "002384", "启明星辰" to "002439", "北方华创" to "002371",
        "瑞芯微" to "603893", "天齐锂业" to "002466", "中矿资源" to "002738",
        "永兴材料" to "002756", "恒宝股份" to "002104", "楚天龙" to "003040",
        "珂玛科技" to "301611", "东方嘉盛" to "002889"
    )

    fun resolve(input: String): Pair<String, String>? {
        val s = input.replace("\\u3000", " ").trim()
        Regex("(?<!\\d)(\\d{6})(?!\\d)").find(s)?.let { m ->
            val code = m.groupValues[1]
            return (stocks.entries.firstOrNull { it.value == code }?.key ?: "股票 $code") to code
        }
        val hit = stocks.entries.firstOrNull { s.contains(it.key) } ?: return null
        return hit.key to hit.value
    }
}
