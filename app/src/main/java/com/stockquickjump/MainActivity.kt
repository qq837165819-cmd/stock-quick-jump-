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
        val l = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(32, 48, 32, 32) }
        l.addView(TextView(this).apply {
            textSize = 22f
            text = "股票快跳 0.5.0\n支持多应用长按股票文字识别，并尝试识别点击图片后的屏幕文字。"
        })
        l.addView(TextView(this).apply {
            textSize = 14f
            text = "使用说明：开启无障碍服务后，在微信、淘股吧等应用长按股票名称；查看股票图片时点击图片，程序会尝试读取当前屏幕并进行中文 OCR。图片识别需要 Android 11 或更高版本，并受应用页面和系统限制。"
        })
        l.addView(Button(this).apply {
            text = "开启无障碍自动跳转"
            setOnClickListener { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
        })
        l.addView(Button(this).apply {
            text = "测试：华亚智能 003043"
            setOnClickListener {
                getSharedPreferences("jump", MODE_PRIVATE).edit().putString("pending_code", "003043").apply()
                packageManager.getLaunchIntentForPackage("com.hexin.plat.android")?.let { startActivity(it) }
            }
        })
        setContentView(l)
    }
}
