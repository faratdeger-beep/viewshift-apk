package com.viewshift.panel

import android.content.ComponentName
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.IBinder
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.appcompat.app.AppCompatActivity
import rikka.shizuku.IPrivilegedService
import rikka.shizuku.Shizuku

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private var privilegedService: IPrivilegedService? = null
    private val shizukuReqCode = 1001

    private val userServiceArgs by lazy {
        Shizuku.UserServiceArgs(ComponentName(packageName, ShellUserService::class.java.name))
            .daemon(false)
            .processNameSuffix("viewshift_service")
            .debuggable(true)
            .version(1)
    }

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            privilegedService = IPrivilegedService.Stub.asInterface(service)
            pushStatus("Shizuku servisi bağlı")
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            privilegedService = null
            pushStatus("Servis bağlantısı kesildi")
        }
    }

    private val binderReceivedListener = Shizuku.OnBinderReceivedListener {
        checkAndBindShizuku()
    }

    private val permissionResultListener = Shizuku.OnRequestPermissionResultListener { requestCode, grantResult ->
        if (requestCode == shizukuReqCode && grantResult == PackageManager.PERMISSION_GRANTED) {
            bindServiceSafe()
        } else {
            pushStatus("Shizuku izni verilmedi")
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        webView = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            webViewClient = WebViewClient()
            addJavascriptInterface(ShizukuBridge(), "AndroidBridge")
            loadUrl("file:///android_asset/index.html")
        }
        setContentView(webView)

        Shizuku.addBinderReceivedListenerSticky(binderReceivedListener)
        Shizuku.addRequestPermissionResultListener(permissionResultListener)
    }

    private fun checkAndBindShizuku() {
        if (!Shizuku.pingBinder()) {
            pushStatus("Shizuku aktif değil")
            return
        }
        if (Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) {
            bindServiceSafe()
        } else {
            Shizuku.requestPermission(shizukuReqCode)
        }
    }

    private fun bindServiceSafe() {
        try {
            Shizuku.bindUserService(userServiceArgs, serviceConnection)
            pushStatus("İzin tamam, servis bağlanıyor...")
        } catch (e: Exception) {
            pushStatus("Bağlantı hatası: ${e.message}")
        }
    }

    private fun pushStatus(message: String) {
        val safe = message.replace("'", "\\'")
        runOnUiThread {
            webView.evaluateJavascript("window.onShizukuStatus && window.onShizukuStatus('$safe');", null)
        }
    }

    inner class ShizukuBridge {
        @JavascriptInterface
        fun connect() {
            runOnUiThread { checkAndBindShizuku() }
        }

        @JavascriptInterface
        fun runCommand(cmd: String) {
            val svc = privilegedService
            if (svc == null) {
                pushStatus("Önce Shizuku servisine bağlan")
                return
            }
            Thread {
                val result = svc.execCommand(cmd)
                pushStatus(if (result.isBlank()) "Komut gönderildi" else result)
            }.start()
        }
    }

    override fun onDestroy() {
        Shizuku.removeBinderReceivedListener(binderReceivedListener)
        Shizuku.removeRequestPermissionResultListener(permissionResultListener)
        super.onDestroy()
    }
}
