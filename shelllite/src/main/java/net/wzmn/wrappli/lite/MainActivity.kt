package net.wzmn.wrappli.lite

import android.Manifest
import android.annotation.SuppressLint
import android.annotation.TargetApi
import android.app.Activity
import android.app.DownloadManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkRequest
import android.net.Uri
import android.net.http.SslError
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Base64
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.GeolocationPermissions
import android.webkit.JavascriptInterface
import android.webkit.MimeTypeMap
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.SslErrorHandler
import android.webkit.URLUtil
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import net.wzmn.wrappli.webmanifest.LinkHandler
import net.wzmn.wrappli.webmanifest.PlainHttp
import net.wzmn.wrappli.webmanifest.UserAgents
import org.json.JSONObject
import java.io.File
import java.io.OutputStream
import java.util.UUID

private const val TAG = "WrappliLite"
private const val PICK_FILES = 1
private const val STORAGE = 2
private const val BLOB_LIMIT = 64 * 1024 * 1024

/** When the engine's process stopped last, and whether that was soon after the time before. */
private var stoppedAt = 0L
private var stoppedAgain = false

/** One site in one WebView, for Android 5 and newer. */
@Suppress("DEPRECATION")
class MainActivity : Activity() {
    private lateinit var config: LiteConfig
    private lateinit var link: LiteLink
    private lateinit var web: WebView
    private lateinit var pull: PullLayout
    private lateinit var progress: ProgressBar
    private lateinit var overlay: LinearLayout
    private lateinit var overlayTitle: TextView
    private lateinit var overlayText: TextView
    private lateinit var rotate: Button

    private val httpSignIn = HttpSignIn(this)

    private var customView: View? = null
    private var customCallback: WebChromeClient.CustomViewCallback? = null
    private var orientationBefore = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
    private var fileCallback: ValueCallback<Array<Uri>>? = null
    /** The downloads that wait for the permission to save files. One question for all of them. */
    private val waitingForStorage = ArrayList<() -> Unit>()
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    private var lastTouch = 0L
    @Volatile private var mainUrl = ""
    @Volatile private var mainHost: String? = null
    private var failedUrl: String? = null
    private var triedCache = false
    private var failed = false
    private var webGone = false
    private var offlineSaved = false

    /** Files being read by the page now; the page's answers come on another thread. */
    private val blobTokens = java.util.Collections.synchronizedSet(HashSet<String>())

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        config = LiteConfig.load(this)
        offlineSaved = getSharedPreferences("wrappli_lite", Context.MODE_PRIVATE).getBoolean("offline_saved", false)
        link = LiteLink(applicationContext, config.managerPackage, config.managerCertSha256)
        if (config.blockAds) AdBlock.start(link, config.startUrl.host)
        if (config.incognito && state == null) forget()
        colorBars()
        web = WebView(this)
        buildViews()
        setUpWeb()
        watchNetwork()
        // The page was too much for the phone twice in a short time: it is loaded again only at the user's word.
        if (state != null && stoppedAgain) {
            stoppedAgain = false
            showProblem(R.string.error_title, config.startUrl.host.orEmpty())
            return
        }
        val asked = addressFrom(intent)
        if (asked != null && state == null) {
            load(asked)
        } else if (state == null || config.incognito || web.restoreState(state) == null) {
            load(config.startUrl.toString())
        }
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun isLight(c: Int) = (Color.red(c) * 299 + Color.green(c) * 587 + Color.blue(c) * 114) / 1000 > 160

    private fun colorBars() {
        val color = config.themeColor ?: config.backgroundColor ?: return
        val canDarkenIcons = Build.VERSION.SDK_INT >= 23
        window.statusBarColor = if (isLight(color) && !canDarkenIcons) {
            Color.rgb(Color.red(color) / 2, Color.green(color) / 2, Color.blue(color) / 2)
        } else {
            color
        }
        if (canDarkenIcons && isLight(color)) {
            window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
        }
    }

    private fun buildViews() {
        val root = FrameLayout(this)
        val background = config.backgroundColor ?: Color.rgb(18, 18, 18)
        root.setBackgroundColor(background)
        web.setBackgroundColor(background)

        pull = PullLayout(this, web)
        pull.on = config.pullRefresh
        pull.onRefresh = { reload() }
        root.addView(pull, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))

        progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            visibility = View.GONE
        }
        root.addView(progress, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, dp(3), Gravity.TOP))

        val ink = if (isLight(background)) Color.BLACK else Color.WHITE
        overlayTitle = TextView(this).apply {
            textSize = 20f
            gravity = Gravity.CENTER
            setTextColor(ink)
        }
        overlayText = TextView(this).apply {
            gravity = Gravity.CENTER
            setTextColor(ink)
            setPadding(0, dp(12), 0, dp(16))
        }
        overlay = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(32), dp(32), dp(32), dp(32))
            setBackgroundColor(background)
            isClickable = true
            visibility = View.GONE
            addView(overlayTitle)
            addView(overlayText)
            addView(Button(context).apply {
                setText(R.string.retry)
                setOnClickListener { retry() }
            }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        }
        root.addView(overlay, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        setContentView(root)

        rotate = Button(this).apply {
            setText(R.string.rotate)
            alpha = 0.8f
            setOnClickListener {
                requestedOrientation = if (resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE) {
                    ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
                } else {
                    ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                }
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun setUpWeb() {
        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            useWideViewPort = true
            loadWithOverviewMode = true
            builtInZoomControls = true
            displayZoomControls = false
            allowFileAccess = false
            val own = userAgentString
            userAgentString = when {
                config.userAgentMode == UserAgents.MODE_WEBVIEW -> own
                config.userAgentMode == UserAgents.MODE_COMPUTER -> UserAgents.computerLike(own)
                config.userAgentMode == UserAgents.MODE_CUSTOM && config.userAgentCustom != null -> config.userAgentCustom
                config.desktop -> UserAgents.desktopLike(own)
                else -> UserAgents.chromeLike(own)
            }
        }
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true)
        web.addJavascriptInterface(Blobs(), "wrappliLite")
        web.webViewClient = Pages()
        web.webChromeClient = Chrome()
        web.setDownloadListener { url, userAgent, disposition, mime, _ -> download(url, userAgent, disposition, mime) }
        chooseCache()
    }

    private fun applyUserAgent() {
        val own = WebSettings.getDefaultUserAgent(this)
        web.settings.userAgentString = when {
            config.userAgentMode == UserAgents.MODE_WEBVIEW -> own
            config.userAgentMode == UserAgents.MODE_COMPUTER -> UserAgents.computerLike(own)
            config.userAgentMode == UserAgents.MODE_CUSTOM && config.userAgentCustom != null -> config.userAgentCustom
            config.desktop -> UserAgents.desktopLike(own)
            else -> UserAgents.chromeLike(own)
        }
    }

    // --- loading, offline and errors

    private fun online(): Boolean =
        (getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager).activeNetworkInfo?.isConnected == true

    private fun metered(): Boolean =
        (getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager).isActiveNetworkMetered

    /** Without a network (or in Offline only once cached), what the cache holds is shown, however old. */
    private fun chooseCache() {
        web.settings.cacheMode = when {
            config.offlineOnly && offlineSaved -> WebSettings.LOAD_CACHE_ONLY
            config.offlineCopy && !online() -> WebSettings.LOAD_CACHE_ELSE_NETWORK
            else -> WebSettings.LOAD_DEFAULT
        }
    }

    /** `http:` becomes `https:` unless this app may use plain http there. */
    private fun safe(url: String): String {
        val uri = Uri.parse(url)
        return if (uri.scheme == "http" && !PlainHttp.allows(config.plainHttp, uri.host)) "https" + url.substring(4) else url
    }

    private fun load(url: String) {
        overlay.visibility = View.GONE
        triedCache = false
        chooseCache()
        web.loadUrl(safe(url))
    }

    private fun reload() {
        triedCache = false
        chooseCache()
        web.reload()
    }

    private fun retry() {
        load(failedUrl ?: web.url ?: config.startUrl.toString())
    }

    private fun showProblem(title: Int, text: String) {
        overlayTitle.setText(title)
        overlayText.text = text
        overlay.visibility = View.VISIBLE
        pull.done()
    }

    private fun watchNetwork() {
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                runOnUiThread {
                    if (isDestroyed) return@runOnUiThread
                    chooseCache()
                    if (overlay.visibility == View.VISIBLE) retry()
                }
            }
        }
        networkCallback = callback
        (getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager)
            .registerNetworkCallback(NetworkRequest.Builder().build(), callback)
    }

    private fun isYouTube(url: String?): Boolean {
        val host = url?.let { Uri.parse(it).host } ?: return false
        return host == "youtube.com" || host.endsWith(".youtube.com")
    }

    private fun injectPageScripts(view: WebView, url: String) {
        val host = Uri.parse(url).host
        // Since WebView 131 a picture held long is dragged, and letting it go freezes the whole phone on Android 8, for which no
        // newer engine comes (chromium; found by EinkBro, issue 629): there it is not dragged.
        if (Build.VERSION.SDK_INT in 26..27) view.evaluateJavascript("window.__wrNoDrag||(window.__wrNoDrag=1,addEventListener('dragstart',function(e){e.preventDefault()},true))", null)
        if (config.blockAds) {
            if (isYouTube(url)) view.evaluateJavascript(AdBlock.YOUTUBE_SCRIPT, null)
            AdBlock.hideScript(host)?.let { view.evaluateJavascript(it, null) }
        }
        if (config.siteTweaks) {
            AdBlock.siteTweakScript(host, config.blockAds)?.let { view.evaluateJavascript(it, null) }
        }
        if (config.saver) {
            val isMetered = metered()
            if (isYouTube(url)) view.evaluateJavascript(AdBlock.youTubeSaverScript(this, isMetered), null)
            else view.evaluateJavascript(AdBlock.videoGuardScript(this), null)
            view.evaluateJavascript(AdBlock.saverScript(isMetered), null)
        }
        if (config.darkenSites) {
            view.evaluateJavascript(AdBlock.DARKEN_SCRIPT, null)
        }
    }

    private inner class Pages : WebViewClient() {
        @Deprecated("The request variant is Android 7")
        override fun shouldOverrideUrlLoading(view: WebView, url: String): Boolean {
            val uri = Uri.parse(url)
            when (val scheme = uri.scheme?.lowercase()) {
                "http", "https" -> {
                    if (safe(url) != url) {
                        view.loadUrl(safe(url))
                        return true
                    }
                    if (config.otherSitesBrowser && !config.isOwnHost(uri.host) && touched()) {
                        val hit = view.hitTestResult
                        val isLink = hit.type == WebView.HitTestResult.SRC_ANCHOR_TYPE ||
                            hit.type == WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE
                        if (isLink) return openElsewhere(uri)
                    }
                    return false
                }
                "about", "data", "blob", "javascript" -> return false
                "file", "content" -> return true
                "intent" -> {
                    val fallback = runCatching { Intent.parseUri(url, Intent.URI_INTENT_SCHEME) }.getOrNull()
                        ?.getStringExtra("browser_fallback_url")
                    if (fallback != null && (fallback.startsWith("https://") || fallback.startsWith("http://"))) {
                        view.loadUrl(safe(fallback))
                    }
                    return true
                }
                else -> {
                    val handler = config.linkHandlers.firstOrNull { it.scheme == scheme }
                    if (handler != null) {
                        view.loadUrl(handler.target(LinkHandler.withSlashes(url)))
                        return true
                    }
                    if (touched()) openElsewhere(uri)
                    return true
                }
            }
        }

        private fun touched() = SystemClock.uptimeMillis() - lastTouch < 3000

        private fun openElsewhere(uri: Uri): Boolean =
            runCatching { startActivity(Intent(Intent.ACTION_VIEW, uri).addCategory(Intent.CATEGORY_BROWSABLE)) }.isSuccess

        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
            val url = request.url
            val host = url.host?.lowercase()
            if (config.localFile && host == config.startUrl.host?.lowercase()) return localPage(request)
            // Android 5 and 6 do not enforce the manifest's ban on plain http for a WebView.
            if (!request.isForMainFrame && url.scheme?.lowercase() == "http" && !PlainHttp.allows(config.plainHttp, host)) {
                return AdBlock.empty()
            }
            val path = url.path.orEmpty()
            val pageHost = mainHost
            if (config.blockAds) {
                AdBlock.metaTelemetryResponse(request, host = host, path = path)?.let { return it }
                if (AdBlock.blocks(request, pageHost, config.isOwnHost(host), host = host, path = path)) return AdBlock.empty()
            }
            val effFonts = config.blockFonts || (config.saver && AdBlock.isDynamicSocial(pageHost))
            if (AdBlock.blocksExtra(request, pageHost, effFonts, config.blockHeavyScripts, host = host, path = path)) return AdBlock.empty()
            return null
        }

        override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
            mainUrl = url
            mainHost = Uri.parse(url).host
            failed = false
            // Another page than the one that just failed: it gets its own try.
            if (url != failedUrl) {
                triedCache = false
                chooseCache()
            }
            injectPageScripts(view, url)
        }

        override fun onPageFinished(view: WebView, url: String) {
            injectPageScripts(view, url)
            pull.done()
            if (!failed && overlay.visibility != View.VISIBLE) {
                if (config.offlineOnly && !offlineSaved && url.startsWith("http")) {
                    offlineSaved = true
                    getSharedPreferences("wrappli_lite", Context.MODE_PRIVATE).edit().putBoolean("offline_saved", true).apply()
                    view.postDelayed({ if (!isDestroyed) chooseCache() }, 2500)
                }
                val cached = view.settings.cacheMode == WebSettings.LOAD_CACHE_ELSE_NETWORK ||
                    view.settings.cacheMode == WebSettings.LOAD_CACHE_ONLY
                Log.i(TAG, "loaded: ${view.title}" + if (cached) " (cache)" else "")
            }
        }

        // The old form, which Android 5 calls; newer versions call it too, for the page itself only.
        @Deprecated("The request variant is Android 6")
        override fun onReceivedError(view: WebView, errorCode: Int, description: String?, failingUrl: String) {
            if (!failingUrl.startsWith("http")) return
            failedUrl = failingUrl
            failed = true
            if (config.offlineCopy && !config.offlineOnly && !triedCache) {
                triedCache = true
                view.post {
                    view.settings.cacheMode = WebSettings.LOAD_CACHE_ELSE_NETWORK
                    view.loadUrl(failingUrl)
                }
                return
            }
            if (online()) {
                showProblem(R.string.error_title, description.orEmpty())
            } else {
                showProblem(R.string.offline_title, getString(R.string.offline_text))
            }
        }

        override fun onReceivedHttpAuthRequest(view: WebView, handler: android.webkit.HttpAuthHandler, host: String?, realm: String?) =
            httpSignIn.ask(view, handler, host, realm, listOf(mainHost, Uri.parse(view.url ?: mainUrl).host))

        override fun onReceivedSslError(view: WebView, handler: SslErrorHandler, error: SslError) {
            handler.cancel()
            if (error.url != mainUrl) return
            failedUrl = error.url
            var text = getString(R.string.ssl_text)
            if (Build.VERSION.SDK_INT < 25) text += "\n\n" + getString(R.string.ssl_old_android)
            showProblem(R.string.ssl_title, text)
        }

        @TargetApi(26)
        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
            (view.parent as? ViewGroup)?.removeView(view)
            view.destroy()
            webGone = true
            val now = SystemClock.elapsedRealtime()
            stoppedAgain = stoppedAt != 0L && now - stoppedAt < 30_000L
            stoppedAt = now
            recreate()
            return true
        }
    }

    /** An app made from an HTML file: the file is inside the app and shows at its own address. */
    private fun localPage(request: WebResourceRequest): WebResourceResponse {
        val path = request.url.path.orEmpty()
        val headers = mapOf("Cache-Control" to "no-store")
        val page = if (path == "/" || path == "" || path == "/index.html") {
            runCatching { assets.open("site/index.html") }.getOrNull()
        } else {
            null
        }
        return if (page != null) {
            WebResourceResponse("text/html", "utf-8", 200, "OK", headers, page)
        } else {
            WebResourceResponse("text/plain", "utf-8", 404, "Not Found", headers, "".byteInputStream())
        }
    }

    // --- progress, full screen video, file picker, permissions

    private inner class Chrome : WebChromeClient() {
        override fun onProgressChanged(view: WebView, newProgress: Int) {
            progress.progress = newProgress
            progress.visibility = if (newProgress < 100) View.VISIBLE else View.GONE
            if (newProgress == 100) pull.done()
        }

        override fun onShowCustomView(view: View, callback: CustomViewCallback) {
            if (customView != null) {
                callback.onCustomViewHidden()
                return
            }
            customView = view
            customCallback = callback
            view.setBackgroundColor(Color.BLACK)
            val decor = window.decorView as FrameLayout
            decor.addView(view, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
            decor.addView(
                rotate,
                FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.END),
            )
            rotate.visibility = View.GONE
            orientationBefore = requestedOrientation
            turnForVideo()
            applyBars()
        }

        override fun onHideCustomView() = leaveFullscreen()

        override fun onShowFileChooser(
            view: WebView,
            callback: ValueCallback<Array<Uri>>,
            params: FileChooserParams,
        ): Boolean {
            fileCallback?.onReceiveValue(null)
            fileCallback = callback
            val types = params.acceptTypes.orEmpty().flatMap { it.split(',') }.map { it.trim().lowercase() }
                .mapNotNull {
                    when {
                        it.startsWith(".") -> MimeTypeMap.getSingleton().getMimeTypeFromExtension(it.substring(1))
                        '/' in it -> it
                        else -> null
                    }
                }.distinct()
            val pick = Intent(Intent.ACTION_GET_CONTENT).addCategory(Intent.CATEGORY_OPENABLE)
            pick.type = types.singleOrNull() ?: "*/*"
            if (types.size > 1) pick.putExtra(Intent.EXTRA_MIME_TYPES, types.toTypedArray())
            if (params.mode == FileChooserParams.MODE_OPEN_MULTIPLE) pick.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
            return try {
                startActivityForResult(Intent.createChooser(pick, params.title), PICK_FILES)
                true
            } catch (e: android.content.ActivityNotFoundException) {
                fileCallback = null
                false
            }
        }

        override fun onPermissionRequest(request: PermissionRequest) = request.deny()

        override fun onGeolocationPermissionsShowPrompt(origin: String, callback: GeolocationPermissions.Callback) =
            callback.invoke(origin, false, false)
    }

    private fun turnForVideo() {
        when (config.videoTurn) {
            "phone" -> return
            "tilt" -> requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR
            "landscape" -> requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            else -> web.evaluateJavascript(
                "(function(){var v=document.querySelectorAll('video');for(var i=0;i<v.length;i++)" +
                    "if(!v[i].paused&&v[i].videoWidth)return v[i].videoHeight>v[i].videoWidth;return false})()",
            ) { portrait ->
                if (customView != null) {
                    requestedOrientation = if (portrait == "true") {
                        ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
                    } else {
                        ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                    }
                }
            }
        }
    }

    private fun leaveFullscreen() {
        val view = customView ?: return
        customView = null
        val decor = window.decorView as FrameLayout
        decor.removeView(view)
        decor.removeView(rotate)
        requestedOrientation = orientationBefore
        applyBars()
        customCallback?.onCustomViewHidden()
        customCallback = null
    }

    /** Status and navigation bar hidden for a full screen video, or all along if the app asks for it. */
    private fun applyBars() {
        val video = customView != null
        var flags = if (Build.VERSION.SDK_INT >= 23) {
            window.decorView.systemUiVisibility and View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
        } else {
            0
        }
        if (video || config.fullScreen) {
            flags = flags or View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
            if (video || !config.keepNavigationBar) flags = flags or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
        }
        window.decorView.systemUiVisibility = flags
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) applyBars()
    }

    private val hideRotate = Runnable { rotate.visibility = View.GONE }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_UP) {
            lastTouch = SystemClock.uptimeMillis()
            if (customView != null) {
                rotate.visibility = View.VISIBLE
                rotate.removeCallbacks(hideRotate)
                rotate.postDelayed(hideRotate, 3000)
            }
        }
        return super.dispatchTouchEvent(event)
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (requestCode != PICK_FILES) return
        val clip = data?.clipData
        val uris = when {
            resultCode != RESULT_OK || data == null -> null
            clip != null -> Array(clip.itemCount) { clip.getItemAt(it).uri }
            else -> data.data?.let { arrayOf(it) }
        }
        fileCallback?.onReceiveValue(uris)
        fileCallback = null
    }

    // --- downloads

    private fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_SHORT).show()

    /** Android 6 to 9 ask before an app writes to the shared Download folder. */
    private fun withStorage(then: () -> Unit) {
        if (Build.VERSION.SDK_INT >= 23 && Build.VERSION.SDK_INT < 29 &&
            checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED
        ) {
            waitingForStorage += then
            // Asked a second time while the question is open, Android would answer "no" at once.
            if (waitingForStorage.size == 1) requestPermissions(arrayOf(Manifest.permission.WRITE_EXTERNAL_STORAGE), STORAGE)
        } else {
            then()
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        if (requestCode != STORAGE) return
        val all = waitingForStorage.toList()
        waitingForStorage.clear()
        if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
            all.forEach { it() }
        } else if (all.isNotEmpty()) {
            toast(getString(R.string.download_no_permission))
        }
    }

    private fun fileName(name: String) =
        name.replace(Regex("""[/\\:*?"<>|\u0000-\u001f]"""), "_").trimStart('.').takeLast(120).ifEmpty { "download" }

    private fun download(url: String, userAgent: String?, disposition: String?, mime: String?) {
        val name = fileName(URLUtil.guessFileName(url, disposition, mime))
        when {
            url.startsWith("blob:") -> withStorage { readBlob(url, name) }
            url.startsWith("data:") -> withStorage { saveData(name, url) }
            url.startsWith("http") -> withStorage {
                val address = safe(url)
                runCatching {
                    val request = DownloadManager.Request(Uri.parse(address))
                        .setMimeType(mime)
                        .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                        .setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, name)
                    CookieManager.getInstance().getCookie(address)?.let { request.addRequestHeader("Cookie", it) }
                    userAgent?.let { request.addRequestHeader("User-Agent", it) }
                    (getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager).enqueue(request)
                }.onSuccess { toast(getString(R.string.download_started, name)) }
                    .onFailure {
                        Log.w(TAG, "download", it)
                        toast(getString(R.string.download_failed))
                    }
            }
        }
    }

    /** A file the page made in memory can only be read by the page itself. */
    private fun readBlob(url: String, fallbackName: String) {
        val token = UUID.randomUUID().toString()
        blobTokens += token
        val address = JSONObject.quote(url)
        web.evaluateJavascript(
            "(function(u,t,n){var a=document.querySelector('a[download][href=\"'+u+'\"]');" +
                "if(a&&a.getAttribute('download'))n=a.getAttribute('download');" +
                "var x=new XMLHttpRequest();x.open('GET',u);x.responseType='blob';" +
                "x.onload=function(){var b=x.response;if(b.size>$BLOB_LIMIT){wrappliLite.fail(t);return}" +
                "var r=new FileReader();r.onload=function(){wrappliLite.save(t,n,r.result)};r.readAsDataURL(b)};" +
                "x.onerror=function(){wrappliLite.fail(t)};x.send()})($address,'$token',${JSONObject.quote(fallbackName)})",
            null,
        )
    }

    private inner class Blobs {
        @JavascriptInterface
        fun save(token: String, name: String, dataUrl: String) {
            if (!blobTokens.remove(token)) return
            runOnUiThread { saveData(fileName(name), dataUrl) }
        }

        @JavascriptInterface
        fun fail(token: String) {
            if (!blobTokens.remove(token)) return
            runOnUiThread { toast(getString(R.string.download_failed)) }
        }
    }

    private fun saveData(name: String, dataUrl: String) {
        runCatching {
            val comma = dataUrl.indexOf(',')
            require(comma > 0)
            val body = dataUrl.substring(comma + 1)
            val bytes = if (dataUrl.substring(0, comma).endsWith(";base64")) {
                Base64.decode(body, Base64.DEFAULT)
            } else {
                Uri.decode(body).toByteArray()
            }
            openDownload(name).use { it.write(bytes) }
        }.onSuccess { toast(getString(R.string.download_saved, name)) }
            .onFailure { toast(getString(R.string.download_failed)) }
    }

    private fun openDownload(name: String): OutputStream {
        if (Build.VERSION.SDK_INT >= 29) {
            val values = ContentValues().apply { put(MediaStore.MediaColumns.DISPLAY_NAME, name) }
            val uri = requireNotNull(contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values))
            return requireNotNull(contentResolver.openOutputStream(uri))
        }
        val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        dir.mkdirs()
        var file = File(dir, name)
        var n = 1
        while (file.exists()) file = File(dir, "${n++}-$name")
        return file.outputStream()
    }

    // --- links into the app, back, life cycle

    /** A link that opened the app, if it is one of this app's. */
    private fun addressFrom(intent: Intent?): String? {
        val uri = intent?.takeIf { it.action == Intent.ACTION_VIEW }?.data ?: return null
        val scheme = uri.scheme?.lowercase()
        if (scheme == "https" || scheme == "http") return uri.toString().takeIf { config.isOwnHost(uri.host) }
        val handler = config.linkHandlers.firstOrNull { it.scheme == scheme } ?: return null
        return handler.target(LinkHandler.withSlashes(uri.toString()))
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        addressFrom(intent)?.let {
            leaveFullscreen()
            load(it)
        }
    }

    @Deprecated("Activity has nothing else before Android 13")
    override fun onBackPressed() {
        when {
            customView != null -> leaveFullscreen()
            web.canGoBack() -> {
                overlay.visibility = View.GONE
                chooseCache()
                web.goBack()
            }
            else -> super.onBackPressed()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (!config.incognito && !webGone) web.saveState(outState)
    }

    override fun onResume() {
        super.onResume()
        main.removeCallbacks(rest)
        if (!webGone) { web.resumeTimers(); web.onResume() }
        refreshFromManager()
    }

    /** Pulls live config and adblock list updates from Wrappli Manager (no-op when standalone). */
    private fun refreshFromManager() {
        val current = config
        if (current.managerPackage == null) return
        if (current.blockAds) AdBlock.recheck(link, current.startUrl.host)
        Thread({
            val liveJson = runCatching { link.call("config")?.getString("config") }.getOrNull() ?: return@Thread
            if (!LiteConfig.saveLive(applicationContext, liveJson)) return@Thread
            val updated = runCatching { LiteConfig.load(applicationContext) }.getOrNull() ?: return@Thread
            runOnUiThread {
                if (isDestroyed || webGone) return@runOnUiThread
                val prev = config
                config = updated
                pull.on = updated.pullRefresh
                colorBars()
                applyBars()
                applyUserAgent()
                if (updated.blockAds) AdBlock.start(link, updated.startUrl.host)
                chooseCache()
                val needsReload = prev.desktop != updated.desktop ||
                    prev.userAgentMode != updated.userAgentMode ||
                    prev.userAgentCustom != updated.userAgentCustom ||
                    prev.blockAds != updated.blockAds ||
                    prev.darkenSites != updated.darkenSites ||
                    prev.siteTweaks != updated.siteTweaks ||
                    prev.blockFonts != updated.blockFonts ||
                    prev.blockHeavyScripts != updated.blockHeavyScripts ||
                    prev.saver != updated.saver
                if (needsReload) reload()
            }
        }, "wrappli-lite-config").apply { isDaemon = true; start() }
    }

    /** A minute after the app was left its page stops asking for news; later while a file is on its way up. */
    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    private var sent = 0L
    private var rests = 0
    private val rest = object : Runnable {
        override fun run() {
            val now = android.net.TrafficStats.getUidTxBytes(android.os.Process.myUid())
            if (now - sent > 200_000 && ++rests < 5) { sent = now; main.postDelayed(this, 60_000) }
            else if (!webGone && !isDestroyed) web.pauseTimers()
        }
    }

    override fun onStop() {
        sent = android.net.TrafficStats.getUidTxBytes(android.os.Process.myUid()); rests = 0
        main.removeCallbacks(rest)
        if (!isChangingConfigurations) main.postDelayed(rest, 60_000)
        super.onStop()
    }

    override fun onPause() {
        if (!webGone) web.onPause()
        CookieManager.getInstance().flush()
        super.onPause()
    }

    private fun forget() {
        CookieManager.getInstance().removeAllCookies(null)
        WebStorage.getInstance().deleteAllData()
        WebView(this).run {
            clearCache(true)
            destroy()
        }
    }

    override fun onDestroy() {
        main.removeCallbacks(rest)
        httpSignIn.close()
        networkCallback?.let {
            (getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager).unregisterNetworkCallback(it)
        }
        if (config.incognito && isFinishing) forget()
        if (!webGone) {
            (web.parent as? ViewGroup)?.removeView(web)
            web.destroy()
        }
        super.onDestroy()
    }
}
