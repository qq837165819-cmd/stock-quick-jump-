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
        StockResolver.initialize(applicationContext)
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(32, 48, 32, 32)
        }
        layout.addView(TextView(this).apply {
            textSize = 22f
            text = "股票快跳 0.5.2"
        })
        layout.addView(TextView(this).apply {
            textSize = 14f
            text = "支持尽可能多的应用长按/选择股票文字；点击图片后自动尝试中文 OCR（兼容图片外层容器）。股票名单联网更新并缓存在本机。"
        })
        layout.addView(TextView(this).apply {
            textSize = 13f
            text = "提示：不同应用开放给 Android 的文字信息不同，部分页面可能无法读取。图片 OCR 需要 Android 11 或更高版本，且受页面防截屏限制。"
        })
        layout.addView(Button(this).apply {
            text = "开启无障碍自动跳转"
            setOnClickListener { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
        })
        layout.addView(Button(this).apply {
            text = "立即更新 A 股名单"
            setOnClickListener {
                StockResolver.refresh(applicationContext, force = true)
                text = "已发起更新（需联网，完成后自动缓存）"
            }
        })
        layout.addView(Button(this).apply {
            text = "测试：华亚智能 003043"
            setOnClickListener {
                getSharedPreferences("jump", MODE_PRIVATE).edit().putString("pending_code", "003043").apply()
                packageManager.getLaunchIntentForPackage("com.hexin.plat.android")?.let { startActivity(it) }
            }
        })
        setContentView(layout)
    }
}
