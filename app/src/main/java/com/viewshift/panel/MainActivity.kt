package com.viewshift.panel

import android.annotation.SuppressLint
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.appcompat.app.AppCompatActivity
import rikka.shizuku.Shizuku
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private val ioExecutor = Executors.newSingleThreadExecutor()
    private val shizukuReqCode = 1001

    private val permissionListener = Shizuku.OnRequestPermissionResultListener { requestCode, grantResult ->
        if (requestCode == shizukuReqCode) {
            val granted = grantResult == PackageManager.PERMISSION_GRANTED
            pushStatus(granted, if (granted) "Shizuku bağlı" else "İzin reddedildi")
            pushLog(if (granted) "Shizuku izni verildi." else "Shizuku izni reddedildi.")
        }
    }

    private val binderReceivedListener = Shizuku.OnBinderReceivedListener {
        checkAndSyncShizuku(requestIfNeeded = false)
    }

    private val binderDeadListener = Shizuku.OnBinderDeadListener {
        pushStatus(false, "Shizuku servisi kapandı")
        pushLog("Shizuku binder bağlantısı koptu.")
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        Shizuku.addRequestPermissionResultListener(permissionListener)
        Shizuku.addBinderReceivedListenerSticky(binderReceivedListener)
        Shizuku.addBinderDeadListener(binderDeadListener)

        webView = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.cacheMode = WebSettings.LOAD_DEFAULT
            settings.mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
            webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView?, url: String?) {
                    super.onPageFinished(view, url)
                    checkAndSyncShizuku(requestIfNeeded = false)
                    pushLicense(true, "Aktif")
                }
            }
            webChromeClient = WebChromeClient()
            addJavascriptInterface(AndroidBridge(), "AndroidBridge")
            loadUrl("file:///android_asset/index.html")
        }

        setContentView(webView)
    }

    override fun onResume() {
        super.onResume()
        checkAndSyncShizuku(requestIfNeeded = false)
    }

    override fun onDestroy() {
        Shizuku.removeRequestPermissionResultListener(permissionListener)
        Shizuku.removeBinderReceivedListener(binderReceivedListener)
        Shizuku.removeBinderDeadListener(binderDeadListener)
        ioExecutor.shutdownNow()
        super.onDestroy()
    }

    private fun needsRuntimePermission(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.M

    private fun hasShizukuPermission(): Boolean {
        if (!needsRuntimePermission()) return true
        return try {
            Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        } catch (_: Throwable) {
            false
        }
    }

    private fun checkAndSyncShizuku(requestIfNeeded: Boolean) {
        if (!Shizuku.pingBinder()) {
            pushStatus(false, "Shizuku çalışmıyor")
            return
        }
        if (hasShizukuPermission()) {
            pushStatus(true, "Shizuku bağlı")
        } else if (requestIfNeeded && needsRuntimePermission()) {
            try {
                Shizuku.requestPermission(shizukuReqCode)
                pushStatus(false, "İzin bekleniyor")
            } catch (e: Throwable) {
                pushStatus(false, "İzin hatası")
                pushLog("requestPermission hatası: ${e.message ?: e.javaClass.simpleName}")
            }
        } else {
            pushStatus(false, "İzin gerekli")
        }
    }

    private fun escapeJs(text: String): String =
        text.replace("\\", "\\\\")
            .replace("'", "\\'")
            .replace("\r", "")
            .replace("\n", " | ")

    private fun pushStatus(connected: Boolean, message: String) {
        val safe = escapeJs(message)
        runOnUiThread {
            if (::webView.isInitialized) {
                webView.evaluateJavascript("window.onShizukuStatus($connected, '$safe');", null)
            }
        }
    }

    private fun pushLog(message: String) {
        val safe = escapeJs(message)
        runOnUiThread {
            if (::webView.isInitialized) {
                webView.evaluateJavascript(
                    "if (typeof window.onCommandLog === 'function') { window.onCommandLog('$safe'); }",
                    null
                )
            }
        }
    }

    private fun pushLicense(active: Boolean, message: String) {
        val safe = escapeJs(message)
        runOnUiThread {
            if (::webView.isInitialized) {
                webView.evaluateJavascript("window.onLicenseStatus($active, '$safe');", null)
            }
        }
    }

    private fun invokeShizukuProcess(cmd: Array<String>): Process {
        val method = Shizuku::class.java.getDeclaredMethod(
            "newProcess",
            Array<String>::class.java,
            Array<String>::class.java,
            String::class.java
        )
        method.isAccessible = true
        return method.invoke(null, cmd, null, null) as Process
    }

    private fun execShizukuShell(command: String) {
        ioExecutor.execute {
            if (!Shizuku.pingBinder()) {
                pushStatus(false, "Binder bağlı değil")
                pushLog("Hata: Shizuku binder bağlı değil.")
                return@execute
            }
            if (!hasShizukuPermission()) {
                pushStatus(false, "İzin gerekli")
                pushLog("Hata: Shizuku izni verilmemiş.")
                return@execute
            }

            try {
                val process = invokeShizukuProcess(arrayOf("sh", "-c", command))
                val out = BufferedReader(InputStreamReader(process.inputStream)).readText().trim()
                val err = BufferedReader(InputStreamReader(process.errorStream)).readText().trim()
                val exit = process.waitFor()

                val summary = when {
                    exit != 0 && err.isNotEmpty() -> "Hata ($exit): $err"
                    exit != 0 -> "Hata ($exit): $command"
                    err.isNotEmpty() -> "Uyarı ($exit): $err"
                    out.isNotEmpty() -> "OK ($exit): $out"
                    else -> "OK ($exit): $command"
                }
                pushLog(summary)
            } catch (e: Throwable) {
                pushLog("Shell hatası (${e.javaClass.simpleName}): ${e.message ?: "erişim reddedildi"}")
            }
        }
    }

    inner class AndroidBridge {

        @JavascriptInterface
        fun connectShizuku() {
            runOnUiThread {
                checkAndSyncShizuku(requestIfNeeded = true)
            }
        }

        @JavascriptInterface
        fun requestShizukuPermission() {
            connectShizuku()
        }

        @JavascriptInterface
        fun checkShizukuStatus() {
            runOnUiThread {
                checkAndSyncShizuku(requestIfNeeded = false)
            }
        }

        @JavascriptInterface
        fun runCommand(cmd: String) {
            val trimmed = cmd.trim()
            if (trimmed.isEmpty()) return

            val normalized = if (trimmed.startsWith("wm size ") && !trimmed.contains("reset")) {
                "wm density reset && $trimmed"
            } else {
                trimmed
            }
            execShizukuShell(normalized)
        }

        @JavascriptInterface
        fun execShell(cmd: String) = runCommand(cmd)

        @JavascriptInterface
        fun launchApp(packageName: String) {
            runOnUiThread {
                val intent = packageManager.getLaunchIntentForPackage(packageName)
                if (intent != null) {
                    startActivity(intent)
                } else {
                    pushLog("Uygulama bulunamadı: $packageName")
                }
            }
        }
    }
}
