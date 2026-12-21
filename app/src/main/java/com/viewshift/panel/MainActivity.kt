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
        }
    }

    private val binderReceivedListener = Shizuku.OnBinderReceivedListener {
        checkAndSyncShizuku(requestIfNeeded = false)
    }

    private val binderDeadListener = Shizuku.OnBinderDeadListener {
        pushStatus(false, "Shizuku servisi kapandı")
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

    private fun isPreMarshmallow(): Boolean = Build.VERSION.SDK_INT < Build.VERSION_CODES.M

    private fun checkAndSyncShizuku(requestIfNeeded: Boolean) {
        if (!Shizuku.pingBinder()) {
            pushStatus(false, "Shizuku çalışmıyor")
            return
        }
        if (isPreMarshmallow()) {
            pushStatus(true, "Shizuku bağlı")
            return
        }
        val granted = Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        if (granted) {
            pushStatus(true, "Shizuku bağlı")
        } else if (requestIfNeeded) {
            Shizuku.requestPermission(shizukuReqCode)
            pushStatus(false, "İzin bekleniyor")
        } else {
            pushStatus(false, "İzin gerekli")
        }
    }

    private fun pushStatus(connected: Boolean, message: String) {
        val safe = message.replace("\\", "\\\\").replace("'", "\\'")
        runOnUiThread {
            if (::webView.isInitialized) {
                webView.evaluateJavascript("window.onShizukuStatus($connected, '$safe');", null)
            }
        }
    }

    private fun pushLog(message: String) {
        val safe = message.replace("\\", "\\\\").replace("'", "\\'")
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
        val safe = message.replace("\\", "\\\\").replace("'", "\\'")
        runOnUiThread {
            if (::webView.isInitialized) {
                webView.evaluateJavascript("window.onLicenseStatus($active, '$safe');", null)
            }
        }
    }

    private fun execShizukuShell(command: String) {
        ioExecutor.execute {
            if (!Shizuku.pingBinder()) {
                pushStatus(false, "Binder bağlı değil")
                pushLog("Binder bağlı değil")
                return@execute
            }
            if (!isPreMarshmallow() && Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
                pushStatus(false, "İzin yok")
                pushLog("İzin yok")
                return@execute
            }

            try {
                val method = Shizuku::class.java.getDeclaredMethod(
                    "newProcess",
                    Array<String>::class.java,
                    Array<String>::class.java,
                    String::class.java
                )
                method.isAccessible = true
                val process = method.invoke(
                    null,
                    arrayOf("sh", "-c", command),
                    null,
                    null
                ) as Process

                val out = BufferedReader(InputStreamReader(process.inputStream)).readText().trim()
                val err = BufferedReader(InputStreamReader(process.errorStream)).readText().trim()
                val exit = process.waitFor()

                val summary = when {
                    err.isNotEmpty() -> "Hata ($exit): $err"
                    out.isNotEmpty() -> "OK: $out"
                    else -> "OK ($exit): $command"
                }
                pushLog(summary)
            } catch (e: Exception) {
                val errMsg = "Shell hatası: ${e.message ?: "bilinmeyen"}"
                pushLog(errMsg)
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
