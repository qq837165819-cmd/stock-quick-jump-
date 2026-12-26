package com.stockquickjump

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        StockResolver.initialize(applicationContext)
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(32, 40, 32, 32)
        }
        layout.addView(TextView(this).apply {
            textSize = 22f
            text = "股票快跳 0.9.0"
        })
        layout.addView(TextView(this).apply {
            textSize = 14f
            text = "市场情绪与当前股票买卖确认分开显示。卖出预警将接入 TickDB 实时行情，辅助观察盘口承接、买卖盘变化和逐笔成交。"
            setPadding(0, 10, 0, 12)
        })
        layout.addView(TextView(this).apply {
            textSize = 16f
            text = "TickDB 实时行情配置"
        })
        val keyInput = EditText(this).apply {
            hint = "粘贴 TickDB API Key"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setSingleLine(true)
            setText(TickDbKeyStore.read(this@MainActivity).orEmpty())
        }
        layout.addView(keyInput)
        layout.addView(Button(this).apply {
            text = "安全保存 API Key"
            setOnClickListener {
                val key = keyInput.text?.toString().orEmpty().trim()
                if (key.isBlank()) {
                    Toast.makeText(this@MainActivity, "请先粘贴 API Key", Toast.LENGTH_SHORT).show()
                } else {
                    runCatching { TickDbKeyStore.save(this@MainActivity, key) }
                        .onSuccess { Toast.makeText(this@MainActivity, "已使用 Android Keystore 加密保存", Toast.LENGTH_LONG).show() }
                        .onFailure { Toast.makeText(this@MainActivity, "保存失败：${it.message}", Toast.LENGTH_LONG).show() }
                }
            }
        })
        layout.addView(Button(this).apply {
            text = "清除 API Key"
            setOnClickListener {
                TickDbKeyStore.clear(this@MainActivity)
                keyInput.setText("")
                Toast.makeText(this@MainActivity, "本机 API Key 已清除", Toast.LENGTH_SHORT).show()
            }
        })
        layout.addView(Button(this).apply {
            text = "打开 TickDB 注册 / 获取 Key"
            setOnClickListener { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://tickdb.ai"))) }
        })
        layout.addView(TextView(this).apply {
            textSize = 12f
            text = "注意：免费试用不一定包含 A 股五档盘口和逐笔成交。需确认账户套餐已开通 A 股 depth、trade 权限。API Key 只保存在本机加密区，不写入公开代码仓库。"
            setPadding(0, 8, 0, 14)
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
