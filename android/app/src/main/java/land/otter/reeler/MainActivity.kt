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
import android.webkit.WebChromeClient
import android.webkit.ValueCallback
import android.net.Uri
import android.widget.Toast

/** The local configuration screen is the same site served to LAN browsers. */
class MainActivity : Activity() {
    private lateinit var web: WebView
    private val handler = Handler(Looper.getMainLooper())
    private val home = "http://127.0.0.1:${AdminServer.PORT}/"
    private var attempts = 0
    private var chooser:ValueCallback<Array<Uri>>?=null
    private var downloadUrl:String?=null
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        web = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.userAgentString = settings.userAgentString + " RoverReelerLocal"
            settings.allowFileAccess = false
            settings.allowContentAccess = true // Android document picker grants access only to the selected document.
            // Browser-local theme preferences; appliance settings remain server-owned.
            settings.domStorageEnabled = true
            webChromeClient=object:WebChromeClient(){
                override fun onShowFileChooser(view:WebView,callback:ValueCallback<Array<Uri>>,params:WebChromeClient.FileChooserParams):Boolean {
                    chooser?.onReceiveValue(null);chooser=callback
                    try { startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).setType("application/json").addCategory(Intent.CATEGORY_OPENABLE),101) }
                    catch(e:Exception){chooser=null;callback.onReceiveValue(null)}
                    return true
                }
            }
            setDownloadListener { url,_,_,_,_ ->
                val uri=Uri.parse(url)
                val path=uri.path.orEmpty()
                if(url.startsWith(home)&&(path=="/api/config/backup"||path.matches(Regex("""/api/photos/[a-f0-9]{32}\.jpg""")))){
                    downloadUrl=url
                    val name=if(path.endsWith("/backup"))"reeler-config.json" else "reeler-"+path.substringAfterLast('/')
                    try { startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).setType(if(path.endsWith("/backup"))"application/json" else "image/jpeg")
                        .addCategory(Intent.CATEGORY_OPENABLE).putExtra(Intent.EXTRA_TITLE,name),102) }
                    catch(e:Exception){downloadUrl=null;Toast.makeText(this@MainActivity,"Could not open save dialog",Toast.LENGTH_SHORT).show()}
                }
            }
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
    }
    @Deprecated("Activity document picker callback")
    override fun onActivityResult(requestCode:Int,resultCode:Int,data:Intent?){
        super.onActivityResult(requestCode,resultCode,data)
        val uri=data?.data?.takeIf { resultCode==RESULT_OK }
        when(requestCode){
            101->{chooser?.onReceiveValue(uri?.let { arrayOf(it) });chooser=null}
            102->{
                val url=downloadUrl;downloadUrl=null
                if(url!=null&&uri!=null)Thread {
                    val success=runCatching {
                        val connection=java.net.URL(url).openConnection() as java.net.HttpURLConnection
                        try{
                            connection.connectTimeout=5000;connection.readTimeout=15000
                            connection.instanceFollowRedirects=false
                            check(connection.responseCode==200)
                            val out=contentResolver.openOutputStream(uri) ?: error("Cannot open document")
                            out.use { stream->connection.inputStream.use { it.copyTo(stream) } }
                        }finally{connection.disconnect()}
                    }.isSuccess
                    runOnUiThread { Toast.makeText(this,if(success)"File saved" else "Download failed",Toast.LENGTH_SHORT).show() }
                }.start()
            }
        }
    }
    override fun onResume() {
        super.onResume()
        startForegroundService(Intent(this, ApplianceService::class.java).setAction("land.otter.reeler.MAINTENANCE"))
    }
    override fun onDestroy() {
        chooser?.onReceiveValue(null);chooser=null
        handler.removeCallbacksAndMessages(null)
        web.destroy()
        super.onDestroy()
    }
}
