package com.hkbuseta.widget

import android.Manifest
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import android.webkit.GeolocationPermissions
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.WindowInsetsControllerCompat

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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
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
            webView.restoreState(savedInstanceState)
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
            mediaPlaybackRequiresUserGesture = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            userAgentString = userAgentString + " HKWidgetShell/2.0"
        }

        // 網頁會用 window.HKWidgetBridge.sync(...) 將收藏與步行時間同步過嚟
        webView.addJavascriptInterface(WidgetBridge(this), "HKWidgetBridge")

        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val uri = request?.url ?: return false
                val scheme = uri.scheme?.lowercase() ?: ""
                if (scheme == "http" || scheme == "https") return false
                return try {
                    startActivity(Intent(Intent.ACTION_VIEW, uri))
                    true
                } catch (e: Exception) {
                    true
                }
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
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
        val deep = intent?.getStringExtra(EXTRA_DEEP_LINK)
        val target = when {
            deep.isNullOrBlank() -> HOME_URL
            deep.startsWith("http://") || deep.startsWith("https://") -> deep
            deep.startsWith("#") -> HOME_URL + deep
            else -> HOME_URL + "#/" + deep.trimStart('/')
        }
        webView.loadUrl(target)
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
        super.onPause()
        webView.onPause()
    }

    override fun onResume() {
        super.onResume()
        webView.onResume()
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
        const val HOME_URL = "https://any2263918214-bit.github.io/hk-bus-eta/"
        private const val SPLASH_MIN_MS = 1100L
        private const val SPLASH_MAX_MS = 3500L
    }
}