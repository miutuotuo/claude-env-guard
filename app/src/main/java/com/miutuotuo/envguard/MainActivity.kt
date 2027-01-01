package com.miutuotuo.envguard

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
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
import android.widget.Toast
import androidx.core.content.FileProvider
import org.json.JSONObject
import rikka.shizuku.Shizuku
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.TimeZone
import kotlin.concurrent.thread

class MainActivity : Activity() {

    private lateinit var statusView: TextView
    private var lastCheckPassed = false
    private val expectedZone = "America/Los_Angeles"
    private val homeZone = "Asia/Shanghai"
    private val shizukuRequestCode = 1001

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 64, 48, 48)
        }
        val title = TextView(this).apply {
            text = "Claude Env Guard"
            textSize = 26f
            setTextColor(Color.rgb(30, 30, 30))
        }
        val subtitle = TextView(this).apply {
            text = "启动 Claude / Claude Duet 前先查：时区、出口 IP、VPN、系统语言。\n目标环境：America/Los_Angeles + 美国出口。版本 2.2"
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

        root.addView(title)
        root.addView(subtitle)
        root.addView(statusView)
        root.addView(makeButton("检查环境") { runChecks() })
        root.addView(makeButton("一键切到洛杉矶时区（Shizuku）") { switchZone(expectedZone, autoOff = true) })
        root.addView(makeButton("切回上海时区并恢复自动") { switchZone(homeZone, autoOff = false) })
        root.addView(makeButton("打开系统时区设置（手动）") { openDateSettings() })
        root.addView(makeButton("启动 Claude") { launchApp("com.anthropic.claude", "Claude", force = false) })
        root.addView(makeButton("启动 Claude Duet") { launchApp("com.anthropic.aibo", "Claude Duet", force = false) })
        root.addView(makeButton("不检查直接启动 Claude") { launchApp("com.anthropic.claude", "Claude", force = true) })
        root.addView(makeButton("检查更新") { checkUpdate(manual = true) })
        root.addView(makeButton("IP 纯净度检测（ip.net.coffee）") {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://ip.net.coffee/claude/")))
        })
        root.addView(makeButton("打开 claude.ai") {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://claude.ai")))
        })

        setContentView(ScrollView(this).apply { addView(root) })
        runChecks()
        checkUpdate(manual = false)
    }

    override fun onResume() {
        super.onResume()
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

    private fun openDateSettings() {
        try {
            startActivity(Intent(Settings.ACTION_DATE_SETTINGS))
        } catch (e: Exception) {
            startActivity(Intent(Settings.ACTION_SETTINGS))
        }
    }

    // ---------- Shizuku 改时区 ----------
    private fun switchZone(zone: String, autoOff: Boolean) {
        if (!Shizuku.pingBinder()) {
            AlertDialog.Builder(this)
                .setTitle("Shizuku 未运行")
                .setMessage("一键改时区需要 Shizuku（免 root 的 ADB 级权限）。请先安装并启动 Shizuku（无线调试配对一次即可），再回来点这个按钮。\n\n没装 Shizuku 也可以点「打开系统时区设置」手动改。")
                .setPositiveButton("手动改") { _, _ -> openDateSettings() }
                .setNegativeButton("知道了", null)
                .show()
            return
        }
        if (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
            Shizuku.requestPermission(shizukuRequestCode)
            Toast.makeText(this, "请在 Shizuku 弹窗里授权，然后再点一次", Toast.LENGTH_LONG).show()
            return
        }
        thread {
            val auto = if (autoOff) "0" else "1"
            val cmd = "settings put global auto_time_zone $auto; service call alarm 3 s16 $zone; getprop persist.sys.timezone"
            var result = ""
            try {
                // Shizuku 13.x 的 newProcess 已改为 private，反射调用
                val method = Shizuku::class.java.getDeclaredMethod(
                    "newProcess",
                    Array<String>::class.java,
                    Array<String>::class.java,
                    String::class.java
                )
                method.isAccessible = true
                val proc = method.invoke(null, arrayOf("sh", "-c", cmd), null, null) as Process
                result = proc.inputStream.bufferedReader().readText().trim()
                proc.waitFor()
            } catch (e: Exception) {
                result = "失败：${e.message}"
            }
            runOnUiThread {
                Toast.makeText(this, "时区切换结果：$result", Toast.LENGTH_LONG).show()
                runChecks(showDialog = false)
            }
        }
    }

    // ---------- 环境检查 ----------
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
            conn.setRequestProperty("User-Agent", "ClaudeEnvGuard/2.0")
            if (conn.responseCode != 200) return null
            JSONObject(conn.inputStream.bufferedReader().readText())
        } catch (e: Exception) {
            null
        }
    }

    private fun fetchText(url: String): String? {
        return try {
            val conn = URL(url).openConnection() as HttpURLConnection
            conn.connectTimeout = 8000
            conn.readTimeout = 8000
            conn.setRequestProperty("User-Agent", "ClaudeEnvGuard/2.1")
            if (conn.responseCode != 200) return null
            conn.inputStream.bufferedReader().readText()
        } catch (e: Exception) {
            null
        }
    }

    private fun runChecks(showDialog: Boolean = true) {
        statusView.text = "检查中…（查出口 IP 需要几秒）"
        thread {
            val problems = mutableListOf<String>()
            val lines = mutableListOf<String>()

            val zone = TimeZone.getDefault().id
            if (zone == expectedZone) {
                lines.add("✅ 时区：$zone")
            } else {
                lines.add("❌ 时区：$zone（应为 $expectedZone）")
                problems.add("系统时区是 $zone，不是洛杉矶时区。可用 Shizuku 一键切换，或手动改。")
            }

            val lang = Locale.getDefault().toLanguageTag()
            if (lang.startsWith("en")) lines.add("✅ 系统语言：$lang")
            else lines.add("⚠️ 系统语言：$lang（英文更稳妥，非硬性）")

            if (isVpnActive()) lines.add("✅ VPN：已连接")
            else lines.add("⚠️ VPN：未检测到（代理 TUN 可能测不出，以出口 IP 为准）")

            lines.add(if (Shizuku.pingBinder()) "✅ Shizuku：运行中，可一键改时区" else "⚠️ Shizuku：未运行，一键改时区不可用")

            // 出口 IP 必须测 Claude 域名走的那条路：请求 claude.ai 的 Cloudflare trace，
            // 这样分流规则会把请求送进 Claude 分组，测到的才是 Anthropic 看到的出口。
            // 测 ipapi.co 之类的通用站点只会测到普通海外出口，没有意义。
            val trace = fetchText("https://claude.ai/cdn-cgi/trace")
            var ip = ""
            var country = ""
            var colo = ""
            if (trace != null) {
                for (line in trace.lines()) {
                    val parts = line.split("=", limit = 2)
                    if (parts.size == 2) {
                        when (parts[0]) {
                            "ip" -> ip = parts[1]
                            "loc" -> country = parts[1]
                            "colo" -> colo = parts[1]
                        }
                    }
                }
            }
            if (ip.isEmpty()) {
                lines.add("❌ Claude 出口 IP：查询失败（claude.ai 不通或被拦截）")
                problems.add("claude.ai 的出口 IP 查不到，先确认 Claude 分流和梯子通不通。")
            } else {
                lines.add("🌐 Claude 出口 IP：$ip")
                lines.add("📍 出口国家：$country（Cloudflare 节点 $colo）")
                // 再查这个 IP 的详细地理位置（查的是 IP 本身，与请求走哪条路无关）
                val geo = fetchJson("https://ipapi.co/$ip/json/")
                if (geo != null && geo.optString("city", "").isNotEmpty()) {
                    val city = geo.optString("city", "")
                    val region = geo.optString("region", "")
                    val ipZone = geo.optString("timezone", "")
                    val org = geo.optString("org", "")
                    lines.add("🏠 IP 归属：$city, $region（$ipZone）$org")
                    if (ipZone.isNotEmpty() && ipZone != expectedZone) {
                        lines.add("⚠️ 出口 IP 时区与洛杉矶不一致，注意核对")
                    }
                }
                if (country != "US") {
                    problems.add("Claude 出口 IP 不在美国（当前 $country），不要启动，先切节点。")
                }
            }

            val passed = problems.isEmpty()
            runOnUiThread {
                lastCheckPassed = passed
                val header = if (passed) "✅ 环境正常，可以启动\n\n" else "🚨 环境有问题，先别启动\n\n"
                statusView.text = header + lines.joinToString("\n")
                statusView.setBackgroundColor(
                    if (passed) Color.rgb(232, 245, 233) else Color.rgb(255, 235, 238)
                )
                if (!passed && showDialog) {
                    AlertDialog.Builder(this)
                        .setTitle("环境警告")
                        .setMessage(problems.joinToString("\n\n"))
                        .setPositiveButton("切洛杉矶时区") { _, _ -> switchZone(expectedZone, autoOff = true) }
                        .setNegativeButton("知道了", null)
                        .show()
                }
            }
        }
    }

    // ---------- 启动应用 ----------
    private fun launchApp(pkg: String, name: String, force: Boolean) {
        if (!force && !lastCheckPassed) {
            AlertDialog.Builder(this)
                .setTitle("环境未通过")
                .setMessage("刚才的检查没通过，确定要启动 $name 吗？建议先修好时区和出口 IP。")
                .setPositiveButton("仍然启动") { _, _ -> doLaunch(pkg, name) }
                .setNegativeButton("先不启动", null)
                .show()
            return
        }
        doLaunch(pkg, name)
    }

    private fun doLaunch(pkg: String, name: String) {
        val intent = packageManager.getLaunchIntentForPackage(pkg)
        if (intent != null) {
            startActivity(intent)
        } else {
            AlertDialog.Builder(this)
                .setTitle("没找到 $name")
                .setMessage("手机上没检测到 $name（$pkg），请先从 Google Play 安装。")
                .setPositiveButton("知道了", null)
                .show()
        }
    }

    // ---------- 自动更新 ----------
    private fun checkUpdate(manual: Boolean) {
        thread {
            val json = fetchJson("https://api.github.com/repos/miutuotuo/claude-env-guard/releases/latest")
            if (json == null) {
                if (manual) runOnUiThread {
                    Toast.makeText(this, "查更新失败，稍后再试", Toast.LENGTH_SHORT).show()
                }
                return@thread
            }
            val tag = json.optString("tag_name", "").removePrefix("v")
            val current = packageManager.getPackageInfo(packageName, 0).versionName ?: "0"
            var apkUrl = ""
            val assets = json.optJSONArray("assets")
            if (assets != null) {
                for (i in 0 until assets.length()) {
                    val a = assets.optJSONObject(i) ?: continue
                    if (a.optString("name", "").endsWith(".apk")) {
                        apkUrl = a.optString("browser_download_url", "")
                    }
                }
            }
            runOnUiThread {
                if (tag.isNotEmpty() && tag != current && apkUrl.isNotEmpty()) {
                    AlertDialog.Builder(this)
                        .setTitle("有新版本 v$tag")
                        .setMessage("当前版本 $current，是否下载并安装 v$tag？")
                        .setPositiveButton("更新") { _, _ -> downloadAndInstall(apkUrl) }
                        .setNegativeButton("稍后", null)
                        .show()
                } else if (manual) {
                    Toast.makeText(this, "已是最新版本 $current", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun downloadAndInstall(url: String) {
        Toast.makeText(this, "正在下载更新…", Toast.LENGTH_SHORT).show()
        thread {
            try {
                val dir = File(cacheDir, "updates").apply { mkdirs() }
                val file = File(dir, "claude-env-guard.apk")
                val conn = URL(url).openConnection() as HttpURLConnection
                conn.instanceFollowRedirects = true
                conn.connectTimeout = 15000
                conn.readTimeout = 60000
                conn.inputStream.use { input ->
                    file.outputStream().use { output -> input.copyTo(output) }
                }
                val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
                val intent = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(uri, "application/vnd.android.package-archive")
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                runOnUiThread { startActivity(intent) }
            } catch (e: Exception) {
                runOnUiThread {
                    Toast.makeText(this, "下载失败：${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }
}
