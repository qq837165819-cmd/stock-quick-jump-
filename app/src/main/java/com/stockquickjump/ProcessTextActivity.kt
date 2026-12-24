package com.stockquickjump

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

class ProcessTextActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val raw = when (intent.action) {
            Intent.ACTION_SEND -> intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString().orEmpty()
            else -> intent.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT)?.toString().orEmpty()
        }
        val found = StockResolver.resolve(raw)
        val layout = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(36,48,36,32) }
        layout.addView(TextView(this).apply { textSize = 20f; text = if(found != null) "识别到：${found.first}（${found.second}）" else "没有识别到股票名称或六位代码" })
        if (found != null) {
            layout.addView(Button(this).apply {
                text = "打开同花顺并搜索"
                setOnClickListener {
                    getSharedPreferences("jump", MODE_PRIVATE).edit().putString("pending_code", found.second).apply()
                    val launch = packageManager.getLaunchIntentForPackage("com.hexin.plat.android")
                    if (launch != null) { launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK); startActivity(launch) }
                    else { Toast.makeText(this@ProcessTextActivity, "未找到同花顺，请先安装", Toast.LENGTH_LONG).show() }
                    finish()
                }
            })
            layout.addView(Button(this).apply {
                text = "用浏览器打开行情（备用）"
                setOnClickListener {
                    startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse("https://m.10jqka.com.cn/stockpage/hs_${found.second}/")))
                    finish()
                }
            })
        }
        setContentView(layout)
    }
}