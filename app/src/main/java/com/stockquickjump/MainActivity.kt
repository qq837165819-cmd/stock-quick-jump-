package com.stockquickjump

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

class MainActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val l = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(32,48,32,32) }
        l.addView(TextView(this).apply { textSize=22f; text="股票快跳 0.3"; text = "股票快跳 0.3\\n长按股票文字，在系统菜单中选择“打开同花顺”。" })
        l.addView(Button(this).apply { text="开启无障碍自动搜索"; setOnClickListener { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) } })
        l.addView(Button(this).apply { text="测试：华亚智能 003043"; setOnClickListener {
            getSharedPreferences("jump", MODE_PRIVATE).edit().putString("pending_code","003043").apply()
            packageManager.getLaunchIntentForPackage("com.hexin.plat.android")?.let { startActivity(it) }
        }})
        setContentView(l)
    }
}
