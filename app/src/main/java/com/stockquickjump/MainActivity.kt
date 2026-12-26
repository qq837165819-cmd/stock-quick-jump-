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
            text = "股票快跳 0.9.3"
        })
        layout.addView(TextView(this).apply {
            textSize = 14f
            text = "买入弹窗展示看盘吧板块全量股票；卖出弹窗展示乐咕乐股昨日涨停股今日表现。市场情绪、悬浮拖动及返回功能保持独立。"
        })
        layout.addView(TextView(this).apply {
            textSize = 13f
            text = "提示：自动操作效果取决于同花顺当前版本及其无障碍节点是否开放；图片 OCR 需要 Android 11 或更高版本，且受页面防截屏限制。"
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
