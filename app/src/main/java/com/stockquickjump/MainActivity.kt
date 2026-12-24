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
            text = "股票快跳 0.4.0\n开启无障碍权限后，在微信里长按包含股票名称或代码的消息，尝试自动打开同花顺。"
        })
        l.addView(TextView(this).apply {
            textSize = 14f
            text = "说明：微信不同版本提供的无障碍文字事件可能不同。如果长按消息无法识别，说明该微信界面没有把文字交给系统；此功能需要在你的设备上实测。"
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
