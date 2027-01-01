package com.miutuotuo.envguard

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.TimeZone
import kotlin.concurrent.thread

class MainActivity : Activity() {

    private lateinit var statusView: TextView
    private var lastCheckPassed = false

    private val expectedZone = "America/Los_Angeles"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 64, 48, 48)
        }
        val title = TextView(this).apply {
            text = "🦙 Claude 环境守卫"
            textSize = 26f
            setTextColor(Color.rgb(30, 30, 30))
        }
        val subtitle = TextView(this).apply {
            text = "启动 Claude 前先查：时区、出口 IP、VPN、系统语言。\n目标环境：America/Los_Angeles + 美国加州出口"
            textSize = 15f
            setPadding(0, 16, 0, 32)
            setTextColor(Color.DKGRAY)
        }
        statusView = TextView(this).apply {
            text = "尚未检查，点下面按钮开始。"
            textSize = 16f
            setPadding(32, 32, 32, 32)
            setBackgroundColor(Color.rgb(245, 245, 245))
            setTextColor(Color.rgb(30, 30, 30))
        }
        val checkBtn = makeButton("🔍 检查环境") { runChecks() }
        val tzBtn = makeButton("🕐 打开系统时区设置") {
            try {
                startActivity(Intent(Settings.ACTION_DATE_SETTINGS))
            } catch (e: Exception) {
                startActivity(Intent(Settings.ACTION_SETTINGS))
            }
        }
        val launchBtn = makeButton("🚀 启动 Claude") { launchClaude(force = false) }
        val launchAnywayBtn = makeButton("⚠️ 不检查直接启动 Claude") { launchClaude(force = true) }
        val webBtn = makeButton("🌐 打开 claude.ai") {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://claude.ai")))
        }

        root.addView(title)
        root.addView(subtitle)
        root.addView(statusView)
        root.addView(checkBtn)
        root.addView(tzBtn)
        root.addView(launchBtn)
        root.addView(launchAnywayBtn)
        root.addView(webBtn)

        setContentView(ScrollView(this).apply { addView(root) })
        runChecks()
    }

    override fun onResume() {
        super.onResume()
        // 从系统设置切回来后自动复查时区等本地项
        if (::statusView.isInitialized) runChecks(showDialog = false)
    }

    private fun makeButton(label: String, action: () -> Unit): Button {
        return Button(this).apply {
            text = label
            textSize = 17f
            gravity = Gravity.CENTER
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            lp.topMargin = 28
            layoutParams = lp
            setPadding(0, 36, 0, 36)
            setOnClickListener { action() }
        }
    }

    private fun isVpnActive(): Boolean {
        val cm = getSystemService(ConnectivityManager::class.java) ?: return false
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
    }

    private fun fetchJson(url: String): JSONObject? {
        return try {
            val conn = URL(url).openConnection() as HttpURLConnection
            conn.connectTimeout = 8000
            conn.readTimeout = 8000
            conn.setRequestProperty("User-Agent", "ClaudeEnvGuard/1.0")
            if (conn.responseCode != 200) return null
            val body = conn.inputStream.bufferedReader().readText()
            JSONObject(body)
        } catch (e: Exception) {
            null
        }
    }

    private fun runChecks(showDialog: Boolean = true) {
        statusView.text = "检查中…（查出口 IP 需要几秒）"
        thread {
            val problems = mutableListOf<String>()
            val lines = mutableListOf<String>()

            // 1. 时区
            val zone = TimeZone.getDefault().id
            if (zone == expectedZone) {
                lines.add("✅ 时区：$zone")
            } else {
                lines.add("❌ 时区：$zone（应为 $expectedZone）")
                problems.add("系统时区是 $zone，不是洛杉矶时区。点「打开系统时区设置」，关掉自动时区后手动选 Los Angeles。")
            }

            // 2. 系统语言
            val locale = Locale.getDefault()
            val lang = locale.toLanguageTag()
            if (lang.startsWith("en")) {
                lines.add("✅ 系统语言：$lang")
            } else {
                lines.add("⚠️ 系统语言：$lang（英文更稳妥，非硬性）")
            }

            // 3. VPN
            val vpn = isVpnActive()
            if (vpn) {
                lines.add("✅ VPN：已连接")
            } else {
                lines.add("⚠️ VPN：未检测到（若用代理 App 的 TUN 模式可能测不出，以出口 IP 为准）")
            }

            // 4. 出口 IP
            var ipInfo: JSONObject? = fetchJson("https://ipapi.co/json/")
            var ip = ipInfo?.optString("ip", "") ?: ""
            var country = ipInfo?.optString("country_code", "") ?: ""
            var region = ipInfo?.optString("region", "") ?: ""
            var city = ipInfo?.optString("city", "") ?: ""
            var ipZone = ipInfo?.optString("timezone", "") ?: ""
            if (ip.isEmpty()) {
                ipInfo = fetchJson("https://ipwho.is/")
                if (ipInfo != null && ipInfo.optBoolean("success", false)) {
                    ip = ipInfo.optString("ip", "")
                    country = ipInfo.optString("country_code", "")
                    region = ipInfo.optString("region", "")
                    city = ipInfo.optString("city", "")
                    ipZone = ipInfo.optJSONObject("timezone")?.optString("id", "") ?: ""
                }
            }
            if (ip.isEmpty()) {
                lines.add("❌ 出口 IP：查询失败（网络不通或被拦截）")
                problems.add("出口 IP 查不到，先确认梯子通不通。")
            } else {
                lines.add("🌐 出口 IP：$ip")
                lines.add("📍 位置：$city, $region, $country（$ipZone）")
                if (country != "US") {
                    problems.add("出口 IP 不在美国（当前 $country），不要启动 Claude，先切节点。")
                } else if (ipZone.isNotEmpty() && ipZone != expectedZone) {
                    lines.add("⚠️ 出口时区与洛杉矶不一致，以上位置为准自行判断")
                }
            }

            val passed = problems.isEmpty()
            runOnUiThread {
                lastCheckPassed = passed
                val header = if (passed) "✅ 环境正常，可以启动 Claude\n\n" else "🚨 环境有问题，先别启动\n\n"
                statusView.text = header + lines.joinToString("\n")
                statusView.setBackgroundColor(
                    if (passed) Color.rgb(232, 245, 233) else Color.rgb(255, 235, 238)
                )
                if (!passed && showDialog) {
                    AlertDialog.Builder(this)
                        .setTitle("⚠️ 环境警告")
                        .setMessage(problems.joinToString("\n\n"))
                        .setPositiveButton("去改时区") { _, _ ->
                            try {
                                startActivity(Intent(Settings.ACTION_DATE_SETTINGS))
                            } catch (e: Exception) {
                                startActivity(Intent(Settings.ACTION_SETTINGS))
                            }
                        }
                        .setNegativeButton("知道了", null)
                        .show()
                }
            }
        }
    }

    private fun launchClaude(force: Boolean) {
        if (!force && !lastCheckPassed) {
            AlertDialog.Builder(this)
                .setTitle("⚠️ 环境未通过")
                .setMessage("刚才的检查没通过，确定要启动 Claude 吗？建议先修好时区和出口 IP。")
                .setPositiveButton("仍然启动") { _, _ -> doLaunch() }
                .setNegativeButton("先不启动", null)
                .show()
            return
        }
        doLaunch()
    }

    private fun doLaunch() {
        val intent = packageManager.getLaunchIntentForPackage("com.anthropic.claude")
        if (intent != null) {
            startActivity(intent)
        } else {
            AlertDialog.Builder(this)
                .setTitle("没找到 Claude App")
                .setMessage("手机上没检测到 Claude 应用（com.anthropic.claude）。可以改用浏览器打开 claude.ai。")
                .setPositiveButton("打开 claude.ai") { _, _ ->
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://claude.ai")))
                }
                .setNegativeButton("取消", null)
                .show()
        }
    }
}
