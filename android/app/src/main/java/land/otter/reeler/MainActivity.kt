package land.otter.reeler

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient

/** The local configuration screen is the same site served to LAN browsers. */
class MainActivity : Activity() {
    private lateinit var web: WebView
    private val handler = Handler(Looper.getMainLooper())
    private val home = "http://127.0.0.1:${AdminServer.PORT}/"
    private var attempts = 0
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        web = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.userAgentString = settings.userAgentString + " RoverReelerLocal"
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            // Browser-local theme preferences; appliance settings remain server-owned.
            settings.domStorageEnabled = true
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
                    !request.url.toString().startsWith(home)
                override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                    if (request.isForMainFrame && attempts++ < 15) handler.postDelayed({ if (!isFinishing) view.loadUrl(home) }, 500)
                }
            }
        }
        setContentView(web)
        web.loadUrl(home)
        val missing=NativeBlePermissions.missing(this)
        if(missing.isNotEmpty()&&packageManager.hasSystemFeature("android.hardware.bluetooth_le"))
            requestPermissions(missing.toTypedArray(),42)
    }
    override fun onResume() {
        super.onResume()
        startForegroundService(Intent(this, ApplianceService::class.java).setAction("land.otter.reeler.MAINTENANCE"))
    }
    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        web.destroy()
        super.onDestroy()
    }
}
