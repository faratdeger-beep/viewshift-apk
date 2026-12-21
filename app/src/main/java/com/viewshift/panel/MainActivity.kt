package com.viewshift.panel

import android.annotation.SuppressLint
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.appcompat.app.AppCompatActivity
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private val ioExecutor = Executors.newSingleThreadExecutor()
    private var connectedTarget: String? = null

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        webView = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.cacheMode = WebSettings.LOAD_DEFAULT
            webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView?, url: String?) {
                    super.onPageFinished(view, url)
                    pushStatus(false, "Kablosuz ADB bekleniyor")
                }
            }
            webChromeClient = WebChromeClient()
            addJavascriptInterface(AndroidBridge(), "AndroidBridge")
            loadUrl("file:///android_asset/index.html")
        }
        setContentView(webView)
    }

    override fun onDestroy() {
        ioExecutor.shutdownNow()
        super.onDestroy()
    }

    private fun findAdbBinary(): String? =
        listOf("/data/adb/modules/adb/adb", "/system/bin/adb", "/data/local/tmp/adb")
            .firstOrNull { File(it).canExecute() }

    private fun runProc(cmd: List<String>): Pair<Int, String> {
        return try {
            val p = ProcessBuilder(cmd).redirectErrorStream(true).start()
            val out = BufferedReader(InputStreamReader(p.inputStream)).readText().trim()
            val code = p.waitFor()
            code to out
        } catch (t: Throwable) {
            -1 to (t.message ?: "İşlem başlatılamadı")
        }
    }

    private fun escapeJs(text: String): String =
        text.replace("\\", "\\\\").replace("'", "\\'").replace("\n", " | ")

    private fun pushStatus(ok: Boolean, msg: String) {
        runOnUiThread {
            if (::webView.isInitialized) {
                webView.evaluateJavascript("window.onShizukuStatus($ok, '${escapeJs(msg)}');", null)
            }
        }
    }

    private fun pushLog(msg: String) {
        runOnUiThread {
            if (::webView.isInitialized) {
                webView.evaluateJavascript("window.onCommandLog('${escapeJs(msg)}');", null)
            }
        }
    }

    internal fun execShell(command: String) {
        ioExecutor.execute {
            val adb = findAdbBinary()
            val target = connectedTarget
            val (code, out) = when {
                adb != null && target != null -> runProc(listOf(adb, "-s", target, "shell", command))
                File("/system/xbin/su").exists() || File("/system/bin/su").exists() ->
                    runProc(listOf("su", "-c", command))
                else -> runProc(listOf("sh", "-c", command))
            }
            pushLog(if (code == 0) "OK ($code): $out" else "Hata ($code): $out")
        }
    }

    inner class AndroidBridge {
        @JavascriptInterface
        fun openWirelessDebugging() {
            runOnUiThread {
                startActivity(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS))
                pushLog("Geliştirici Seçenekleri açıldı; Kablosuz hata ayıklama'ya gir.")
            }
        }

        @JavascriptInterface
        fun checkAdbStatus() {
            ioExecutor.execute {
                val adb = findAdbBinary()
                if (adb == null) {
                    pushLog("Cihazda ADB binary bulunamadı (root/su fallback aktif).")
                    return@execute
                }
                val (code, out) = runProc(listOf(adb, "devices"))
                val ok = code == 0 && out.contains("device")
                pushStatus(ok, if (ok) "ADB bağlı ($connectedTarget)" else "ADB bağlı değil")
                pushLog(out)
            }
        }

        @JavascriptInterface
        fun pairWirelessAdb(port: String, code: String) {
            ioExecutor.execute {
                val adb = findAdbBinary()
                if (adb == null) {
                    pushLog("Eşleştirme için cihazda adb binary gerekli (veya adb pair 127.0.0.1:$port $code).")
                    return@execute
                }
                val (rc, out) = runProc(listOf(adb, "pair", "127.0.0.1:$port", code))
                pushLog("Pair ($rc): $out")
            }
        }

        @JavascriptInterface
        fun connectWirelessAdb(port: String) {
            ioExecutor.execute {
                val adb = findAdbBinary()
                if (adb == null) {
                    pushLog("Bağlantı için adb binary bulunamadı.")
                    return@execute
                }
                val target = "127.0.0.1:$port"
                val (rc, out) = runProc(listOf(adb, "connect", target))
                val ok = rc == 0 && out.contains("connected")
                if (ok) connectedTarget = target
                pushStatus(ok, if (ok) "ADB bağlı ($target)" else "Bağlantı başarısız")
                pushLog("Connect ($rc): $out")
            }
        }

        @JavascriptInterface
        fun launchWithAspectSplit(packageName: String, ratio: Double) {
            ioExecutor.execute {
                val intent = packageManager.getLaunchIntentForPackage(packageName)
                if (intent == null) {
                    pushLog("Paket bulunamadı: $packageName")
                    return@execute
                }
                runOnUiThread {
                    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT)
                    startActivity(intent)
                }
                if (ratio > 0) {
                    execShell("am force-stop $packageName; cmd activity start-activity --windowingMode 3 $packageName")
                }
                pushLog("Başlatıldı: $packageName (oran: $ratio)")
            }
        }

        @JavascriptInterface
        fun resetWindowOverride() {
            execShell("wm size reset; wm density reset")
        }

        @JavascriptInterface
        fun runCommand(cmd: String) {
            val trimmed = cmd.trim()
            if (trimmed.isNotEmpty()) execShell(trimmed)
        }
    }
}
