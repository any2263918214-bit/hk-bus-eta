package com.hkbuseta.widget

import android.Manifest
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.net.Uri
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.widget.Toast
import android.view.animation.LinearInterpolator
import android.webkit.GeolocationPermissions
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.webkit.WebViewAssetLoader

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private var splashOverlay: View? = null
    private var splashPulse: ObjectAnimator? = null
    private val uiHandler = Handler(Looper.getMainLooper())
    private var splashShownAt = 0L
    private var splashEnabled = false
    private var splashHidden = false
    private var geoOrigin: String? = null
    private var geoCallback: GeolocationPermissions.Callback? = null
    private var permInFlight = false
    private var autoPermissionAsked = false
    private var reloadAfterLocationGrant = false
    private var assetLoader: WebViewAssetLoader? = null
    private var localFallbackUsed = false
    private var lastDeepHash = ""
    private var fileChooserCallback: ValueCallback<Array<Uri>>? = null
    @Volatile private var trustedPage = false

    /** 只畀同進程 WidgetBridge 檢查：目前 WebView 係咪仍然停喺白名單頁面，未經信任頁面唔可以呼叫原生 JS Bridge。 */
    fun isTrustedPage(): Boolean = trustedPage

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (!granted) {
            Toast.makeText(applicationContext, Lang.t(this, "未開啟通知：下車提醒和出門教練補救提示只會在 App／小工具顯示") ?: "未開啟通知：下車提醒和出門教練補救提示只會在 App／小工具顯示", Toast.LENGTH_LONG).show()
        }
    }

    private val locationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        permInFlight = false
        val granted = result[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
            result[Manifest.permission.ACCESS_COARSE_LOCATION] == true ||
            hasLocationPermission()
        val origin = geoOrigin
        val callback = geoCallback
        geoOrigin = null
        geoCallback = null
        if (origin != null && callback != null) {
            callback.invoke(origin, granted, false)
        } else if (granted && reloadAfterLocationGrant) {
            // 第一次開 App 時權限對話框係喺網頁載入期間彈出：授權後重載一次，等網頁一開波就用得定位
            try {
                webView.reload()
            } catch (e: Exception) {
                // ignore
            }
        }
        reloadAfterLocationGrant = false
    }

    private val fileChooserLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val callback = fileChooserCallback
        fileChooserCallback = null
        if (callback != null) {
            val uri = if (result.resultCode == RESULT_OK) result.data?.data else null
            callback.onReceiveValue(if (uri != null) arrayOf(uri) else null)
        }
    }

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(Lang.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Lang.init(this)
        val showSplash = savedInstanceState == null && !intent.hasExtra(EXTRA_DEEP_LINK)
        setContentView(R.layout.activity_main)
        webView = findViewById(R.id.web_view)
        splashOverlay = findViewById(R.id.splash_overlay)
        webView.setBackgroundColor(ContextCompat.getColor(this, R.color.bg))
        setupSplash(showSplash)
        setupWebView()

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (webView.canGoBack()) {
                    webView.goBack()
                } else {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                }
            }
        })

        if (savedInstanceState != null) {
            // v2.12.48：restoreState 可能回 null（系統回收後冇有效 WebView 狀態），要重新載入入口頁。
            val restored = webView.restoreState(savedInstanceState)
            if (restored == null) loadFromIntent(intent)
        } else {
            loadFromIntent(intent)
        }
        if (!hasLocationPermission()) reloadAfterLocationGrant = true
        if (!showSplash) requestLocationPermissionIfNeeded(auto = true)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        loadFromIntent(intent)
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun setupWebView() {
        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            setGeolocationEnabled(true)
            allowFileAccess = false
            allowContentAccess = false
            javaScriptCanOpenWindowsAutomatically = false
            mediaPlaybackRequiresUserGesture = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            userAgentString = userAgentString + " HKWidgetShell/2.1"
        }

        // 斷網／GitHub Pages 暫時連唔到時，用 APK 內置嘅 www/index.html 做離線後備
        assetLoader = WebViewAssetLoader.Builder()
            .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(this))
            .build()

        // 網頁會用 window.HKWidgetBridge.sync(...) 將收藏與步行時間同步過嚟
        // （WebView 只會載入白名單內嘅受信任頁面，外部連結一律交畀系統瀏覽器）
        webView.addJavascriptInterface(WidgetBridge(this, this), "HKWidgetBridge")

        webView.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(
                view: WebView?,
                request: WebResourceRequest?
            ): WebResourceResponse? {
                val url = request?.url ?: return super.shouldInterceptRequest(view, request)
                return assetLoader?.shouldInterceptRequest(url)
            }

            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val uri = request?.url ?: return false
                val scheme = uri.scheme?.lowercase() ?: ""
                if (scheme == "http" || scheme == "https") {
                    if (isTrustedUrl(uri.toString())) return false
                    trustedPage = false
                    return openExternal(uri)
                }
                trustedPage = false
                return openExternal(uri)
            }

            override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                super.onPageStarted(view, url, favicon)
                trustedPage = url != null && isTrustedUrl(url)
            }

            override fun onReceivedError(
                view: WebView?,
                request: WebResourceRequest?,
                error: WebResourceError?
            ) {
                super.onReceivedError(view, request, error)
                if (request?.isForMainFrame != true) return
                trustedPage = false
                val failedUrl = request.url?.toString().orEmpty()
                if (!localFallbackUsed && isTrustedRemoteUrl(failedUrl)) {
                    localFallbackUsed = true
                    try {
                        Toast.makeText(
                            applicationContext,
                            getString(R.string.offline_fallback_toast),
                            Toast.LENGTH_LONG
                        ).show()
                    } catch (e: Exception) {
                        // ignore
                    }
                    webView.loadUrl(LOCAL_URL + lastDeepHash)
                }
            }

            override fun onReceivedHttpError(
                view: WebView?,
                request: WebResourceRequest?,
                errorResponse: WebResourceResponse?
            ) {
                super.onReceivedHttpError(view, request, errorResponse)
                if (request?.isForMainFrame != true) return
                val code = errorResponse?.statusCode ?: 0
                if (code < 400) return
                trustedPage = false
                val failedUrl = request.url?.toString().orEmpty()
                // v2.12.48：GitHub Pages 回 4xx／5xx 時同連線失敗一樣即時退回 APK 內置 www，唔好白屏。
                if (!localFallbackUsed && isTrustedRemoteUrl(failedUrl)) {
                    localFallbackUsed = true
                    try {
                        Toast.makeText(applicationContext, getString(R.string.offline_fallback_toast), Toast.LENGTH_LONG).show()
                    } catch (e: Exception) { }
                    webView.loadUrl(LOCAL_URL + lastDeepHash)
                }
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                trustedPage = url != null && isTrustedUrl(url)
                if (splashEnabled && !splashHidden) {
                    val elapsed = SystemClock.uptimeMillis() - splashShownAt
                    val remain = (SPLASH_MIN_MS - elapsed).coerceAtLeast(0L)
                    uiHandler.postDelayed({ hideSplash() }, remain)
                } else {
                    requestLocationPermissionIfNeeded(auto = true)
                }
            }
        }

        webView.webChromeClient = object : WebChromeClient() {
            override fun onGeolocationPermissionsShowPrompt(
                origin: String?,
                callback: GeolocationPermissions.Callback?
            ) {
                if (origin == null || callback == null) return
                // v2.12.48：只有白名單受信任來源（GitHub Pages 專案路徑或 APK 本地 assets）先可以取得定位。
                if (!isTrustedOrigin(origin)) {
                    callback.invoke(origin, false, false)
                    return
                }
                if (hasLocationPermission()) {
                    callback.invoke(origin, true, false)
                    return
                }
                geoOrigin = origin
                geoCallback = callback
                requestLocationPermissionIfNeeded(auto = false)
                if (!permInFlight && !hasLocationPermission()) {
                    // 已拒絕且系統唔再彈窗：直接回 false，避免網頁定位一直等
                    geoOrigin = null
                    geoCallback = null
                    callback.invoke(origin, false, false)
                }
            }

            override fun onShowFileChooser(
                webView: WebView?,
                filePathCallback: ValueCallback<Array<Uri>>?,
                fileChooserParams: FileChooserParams?
            ): Boolean {
                fileChooserCallback?.onReceiveValue(null)
                fileChooserCallback = filePathCallback
                return try {
                    val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                        addCategory(Intent.CATEGORY_OPENABLE)
                        type = "*/*"
                        putExtra(
                            Intent.EXTRA_MIME_TYPES,
                            arrayOf("application/json", "text/plain", "application/octet-stream")
                        )
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    fileChooserLauncher.launch(intent)
                    true
                } catch (e: Exception) {
                    fileChooserCallback = null
                    filePathCallback?.onReceiveValue(null)
                    false
                }
            }
        }
    }

    private fun setupSplash(show: Boolean) {
        val overlay = splashOverlay ?: return
        if (!show) {
            overlay.visibility = View.GONE
            applyNormalSystemBars()
            splashHidden = true
            return
        }
        splashEnabled = true
        splashShownAt = SystemClock.uptimeMillis()
        applySplashSystemBars()
        overlay.setOnClickListener { hideSplash() }
        startSplashAnimations()
        uiHandler.postDelayed({ hideSplash() }, SPLASH_MAX_MS)
    }

    private fun startSplashAnimations() {
        val dp = resources.displayMetrics.density
        val halo = findViewById<View>(R.id.splash_halo)
        val bus = findViewById<View>(R.id.splash_bus)
        val title = findViewById<View>(R.id.splash_title)
        val subtitle = findViewById<View>(R.id.splash_subtitle)
        val tagline = findViewById<View>(R.id.splash_tagline)
        val connection = findViewById<View>(R.id.splash_connection)
        val liveDot = findViewById<View>(R.id.splash_live_dot)

        halo.alpha = 0f
        halo.scaleX = 0.72f
        halo.scaleY = 0.72f
        halo.animate()
            .alpha(1f)
            .scaleX(1f)
            .scaleY(1f)
            .setDuration(700L)
            .setInterpolator(DecelerateInterpolator())
            .start()

        bus.alpha = 0f
        bus.scaleX = 0.82f
        bus.scaleY = 0.82f
        bus.translationY = 18f * dp
        bus.animate()
            .alpha(1f)
            .scaleX(1f)
            .scaleY(1f)
            .translationY(0f)
            .setStartDelay(60L)
            .setDuration(620L)
            .setInterpolator(DecelerateInterpolator())
            .start()

        title.alpha = 0f
        title.translationY = 14f * dp
        title.animate()
            .alpha(1f)
            .translationY(0f)
            .setStartDelay(220L)
            .setDuration(440L)
            .setInterpolator(DecelerateInterpolator())
            .start()

        subtitle.alpha = 0f
        subtitle.translationY = 10f * dp
        subtitle.animate()
            .alpha(1f)
            .translationY(0f)
            .setStartDelay(300L)
            .setDuration(420L)
            .setInterpolator(DecelerateInterpolator())
            .start()

        tagline.alpha = 0f
        tagline.translationY = 10f * dp
        tagline.animate()
            .alpha(1f)
            .translationY(0f)
            .setStartDelay(370L)
            .setDuration(420L)
            .setInterpolator(DecelerateInterpolator())
            .start()

        connection.alpha = 0f
        connection.animate()
            .alpha(1f)
            .setStartDelay(500L)
            .setDuration(420L)
            .start()

        splashPulse = ObjectAnimator.ofFloat(liveDot, View.ALPHA, 1f, 0.25f, 1f).apply {
            duration = 1400L
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            start()
        }
    }

    private fun hideSplash() {
        if (!splashEnabled || splashHidden) return
        splashHidden = true
        splashPulse?.cancel()
        splashPulse = null
        val overlay = splashOverlay ?: return
        overlay.animate()
            .alpha(0f)
            .scaleX(1.03f)
            .scaleY(1.03f)
            .setDuration(360L)
            .setInterpolator(DecelerateInterpolator())
            .withEndAction {
                overlay.visibility = View.GONE
                applyNormalSystemBars()
                requestLocationPermissionIfNeeded(auto = true)
            }
            .start()
    }

    private fun applySplashSystemBars() {
        window.statusBarColor = ContextCompat.getColor(this, R.color.splash_bg)
        window.navigationBarColor = ContextCompat.getColor(this, R.color.splash_bg_bottom)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
        }
    }

    private fun applyNormalSystemBars() {
        window.statusBarColor = ContextCompat.getColor(this, R.color.bg)
        window.navigationBarColor = ContextCompat.getColor(this, R.color.widget_surface)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            isAppearanceLightStatusBars = true
            isAppearanceLightNavigationBars = true
        }
    }

    private fun loadFromIntent(intent: Intent?) {
        localFallbackUsed = false
        val deep = intent?.getStringExtra(EXTRA_DEEP_LINK)
        val hash = when {
            deep.isNullOrBlank() -> ""
            deep.startsWith("#") -> deep
            deep.startsWith("http://") || deep.startsWith("https://") -> ""
            else -> "#/" + deep.trimStart('/')
        }
        lastDeepHash = hash
        val home = LOCAL_URL
        val target = when {
            deep.isNullOrBlank() -> home
            deep.startsWith("http://") || deep.startsWith("https://") ->
                if (isTrustedRemoteUrl(deep)) deep else home
            hash.isNotEmpty() -> home + hash
            else -> home
        }
        webView.loadUrl(target)
    }

    private fun isTrustedRemoteUrl(url: String): Boolean {
        return try {
            val uri = Uri.parse(url)
            val scheme = uri.scheme?.lowercase().orEmpty()
            val host = uri.host?.lowercase().orEmpty()
            val path = uri.path.orEmpty()
            scheme == "https" &&
                host == TRUSTED_HOST &&
                (path == TRUSTED_PATH.removeSuffix("/") || path.startsWith(TRUSTED_PATH))
        } catch (e: Exception) {
            false
        }
    }

    private fun isTrustedLocalUrl(url: String): Boolean {
        return try {
            val uri = Uri.parse(url)
            uri.scheme?.lowercase() == "https" &&
                uri.host?.lowercase() == "appassets.androidplatform.net" &&
                uri.path.orEmpty().startsWith("/assets/www/")
        } catch (e: Exception) {
            false
        }
    }

    private fun isTrustedUrl(url: String): Boolean = isTrustedRemoteUrl(url) || isTrustedLocalUrl(url)

    private fun isTrustedOrigin(origin: String?): Boolean {
        return try {
            val uri = Uri.parse(origin ?: return false)
            if (uri.scheme?.lowercase() != "https") return false
            val host = uri.host?.lowercase().orEmpty()
            host == TRUSTED_HOST || host == "appassets.androidplatform.net"
        } catch (e: Exception) {
            false
        }
    }

    private fun openExternal(uri: Uri): Boolean {
        return try {
            val intent = Intent(Intent.ACTION_VIEW, uri).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivity(intent)
            true
        } catch (e: Exception) {
            true
        }
    }

    fun requestNotificationPermissionIfNeeded() {
        if (android.os.Build.VERSION.SDK_INT < 33) return
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) return
        try {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } catch (e: Exception) {
            // ignore
        }
    }

    private fun hasLocationPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED || ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.ACCESS_COARSE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
    }

    private fun requestLocationPermissionIfNeeded(auto: Boolean) {
        if (hasLocationPermission() || permInFlight) return
        if (auto) {
            if (autoPermissionAsked) return
            autoPermissionAsked = true
        }
        permInFlight = true
        try {
            locationPermissionLauncher.launch(
                arrayOf(
                    Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION
                )
            )
        } catch (e: Exception) {
            permInFlight = false
        }
    }

    override fun onPause() {
        visible = false
        super.onPause()
        webView.onPause()
    }

    override fun onResume() {
        super.onResume()
        visible = true
        webView.onResume()
        // v2.12.60：回到前景時通知網頁合併原生背景服務更新的行程進度與權限狀態。
        try {
            webView.evaluateJavascript(
                "(function(){try{window.dispatchEvent(new Event('nextbus-resume'));}catch(e){}})()",
                null
            )
        } catch (e: Exception) { }
        // 回到 App 時重新校準每分鐘 alarm，並刷新一次小工具（避免由系統設定返回後仍然用舊調度）
        WidgetRefreshScheduler.onAppForeground(this)
        uiHandler.postDelayed({ maybePromptExactAlarm() }, 1600L)
    }

    /**
     * Android 12+ 未授予「鬧鐘與提醒」時，每分鐘 alarm 會被系統當 inexact 分批延遲，
     * 小工具就可能要手動撳刷新。每日最多提示一次，引導去系統授權頁。
     */
    private fun maybePromptExactAlarm() {
        if (isFinishing || isDestroyed) return
        if (!WidgetRefreshScheduler.hasWidgets(this)) return
        if (WidgetRefreshScheduler.canScheduleExactAlarms(this)) return
        try {
            val prefs = getSharedPreferences("hk_widget_prefs", MODE_PRIVATE)
            val now = System.currentTimeMillis()
            if (now - prefs.getLong("exact_alarm_prompt_at", 0L) < 24 * 60 * 60 * 1000L) return
            prefs.edit().putLong("exact_alarm_prompt_at", now).apply()
            AlertDialog.Builder(this)
                .setTitle(R.string.exact_alarm_dialog_title)
                .setMessage(R.string.exact_alarm_dialog_msg)
                .setPositiveButton(R.string.exact_alarm_dialog_go) { _, _ ->
                    WidgetRefreshScheduler.openExactAlarmSettings(this)
                }
                .setNegativeButton(R.string.exact_alarm_dialog_later, null)
                .show()
        } catch (e: Exception) {
            // ignore
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        webView.saveState(outState)
    }

    override fun onDestroy() {
        uiHandler.removeCallbacksAndMessages(null)
        splashPulse?.cancel()
        splashPulse = null
        try {
            webView.removeJavascriptInterface("HKWidgetBridge")
            webView.destroy()
        } catch (e: Exception) {
            // ignore
        }
        super.onDestroy()
    }

    companion object {
        const val EXTRA_DEEP_LINK = "deep_link"
        private const val TRUSTED_HOST = "any2263918214-bit.github.io"
        private const val TRUSTED_PATH = "/hk-bus-eta/"
        const val HOME_URL = "https://any2263918214-bit.github.io/hk-bus-eta/"
        private const val LOCAL_URL = "https://appassets.androidplatform.net/assets/www/index.html"
        private const val SPLASH_MIN_MS = 1100L
        private const val SPLASH_MAX_MS = 3500L

        @Volatile
        var visible: Boolean = false
    }
}