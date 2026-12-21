package com.hkbuseta.widget

import android.Manifest
import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.os.Build
import android.os.Bundle
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.Spinner
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import androidx.core.content.ContextCompat
import androidx.core.view.WindowInsetsControllerCompat

/**
 * 新增小工具時（Android 會自動打開）或者長按小工具揀「編輯」時打開。
 * 每個小工具用自己嘅 appWidgetId 儲存：揀邊幾個收藏、最多顯示幾行。
 */
class WidgetConfigActivity : AppCompatActivity() {
    private var appWidgetId = AppWidgetManager.INVALID_APPWIDGET_ID
    private var favorites: List<WidgetFavorite> = emptyList()
    private val selectedKeys = HashSet<String>()
    private lateinit var rowsSpinner: Spinner
    private lateinit var optionsContainer: LinearLayout
    private lateinit var emptyView: View
    private lateinit var openButton: View
    private lateinit var hintEmpty: View
    private lateinit var exactHint: View
    private lateinit var exactBtn: View
    private lateinit var commuteSwitch: SwitchCompat
    private var originalShowCommute = false
    private var finishAfterPermission = false

    // v2.12.43：開啟「顯示出門教練」時要求一次通知權限，畀趕不上補救提示可以推通知
    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (!granted) {
            android.widget.Toast.makeText(
                this,
                Lang.t(this, "未開啟通知：出門教練補救提示只會在小工具顯示") ?: "未開啟通知：出門教練補救提示只會在小工具顯示",
                android.widget.Toast.LENGTH_LONG
            ).show()
        }
        if (finishAfterPermission) {
            finishAfterPermission = false
            finishWithResult()
        }
    }

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(Lang.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        setResult(RESULT_CANCELED)
        super.onCreate(savedInstanceState)
        Lang.init(this)

        appWidgetId = intent?.getIntExtra(
            AppWidgetManager.EXTRA_APPWIDGET_ID,
            AppWidgetManager.INVALID_APPWIDGET_ID
        ) ?: AppWidgetManager.INVALID_APPWIDGET_ID
        if (appWidgetId == AppWidgetManager.INVALID_APPWIDGET_ID) {
            finish()
            return
        }
        // v2.12.48：只接受屬於本 App BusWidgetProvider 嘅 appWidgetId，唔好俾任意 ID 寫入其他小工具設定。
        try {
            val mgr = AppWidgetManager.getInstance(this)
            val info = mgr?.getAppWidgetInfo(appWidgetId)
            val infoOwned = info != null && info.provider?.packageName == packageName &&
                info.provider?.className == BusWidgetProvider::class.java.name
            val ids = mgr?.getAppWidgetIds(android.content.ComponentName(this, BusWidgetProvider::class.java))
            val idOwned = ids != null && ids.contains(appWidgetId)
            if (!infoOwned && !idOwned) {
                finish()
                return
            }
        } catch (e: Exception) {
            finish()
            return
        }

        setContentView(R.layout.activity_widget_config)
        try {
            window.statusBarColor = ContextCompat.getColor(this, R.color.bg)
            WindowInsetsControllerCompat(window, window.decorView).isAppearanceLightStatusBars = true
        } catch (e: Exception) {
            // ignore
        }

        optionsContainer = findViewById(R.id.widget_config_options)
        emptyView = findViewById(R.id.widget_config_empty)
        openButton = findViewById(R.id.widget_config_open)
        rowsSpinner = findViewById(R.id.widget_config_rows_spinner)
        hintEmpty = findViewById(R.id.widget_config_hint_empty)
        exactHint = findViewById(R.id.widget_config_exact_hint)
        exactBtn = findViewById(R.id.widget_config_exact_btn)
        commuteSwitch = findViewById(R.id.widget_config_commute_switch)
        exactBtn.setOnClickListener {
            WidgetRefreshScheduler.openExactAlarmSettings(this)
        }
        updateExactPanel()

        val existing = WidgetStore.getConfig(this, appWidgetId)
        favorites = WidgetStore.getFavorites(this)

        // 已有設定：只揀仍然存在嘅收藏；空集合代表全部收藏；未設定過就預設勾選全部
        if (existing != null) {
            val valid = favorites.map { it.key }.toSet()
            if (existing.selectedKeys.isEmpty()) {
                selectedKeys.addAll(valid)
            } else {
                selectedKeys.addAll(existing.selectedKeys.filter { it in valid })
            }
        } else {
            selectedKeys.addAll(favorites.map { it.key })
        }

        buildOptions()
        buildRowsSpinner(existing?.maxRows ?: 0)
        // v2.12：出門教練嗰行係可選（Pro，目前內測免費）；默認關閉，舊小工具升級後一行都唔變
        originalShowCommute = existing?.showCommute == true
        commuteSwitch.isChecked = originalShowCommute

        findViewById<View>(R.id.widget_config_save).setOnClickListener { saveAndFinish() }
        openButton.setOnClickListener {
            try {
                startActivity(Intent(this, MainActivity::class.java))
            } catch (e: Exception) {
                // ignore
            }
        }
    }

    private fun updateExactPanel() {
        val need = !WidgetRefreshScheduler.canScheduleExactAlarms(this)
        exactHint.visibility = if (need) View.VISIBLE else View.GONE
        exactBtn.visibility = if (need) View.VISIBLE else View.GONE
    }

    override fun onResume() {
        super.onResume()
        if (::exactHint.isInitialized) {
            updateExactPanel()
            WidgetRefreshScheduler.onAppForeground(this)
        }
    }

    private fun buildOptions() {
        optionsContainer.removeAllViews()
        if (favorites.isEmpty()) {
            emptyView.visibility = View.VISIBLE
            openButton.visibility = View.VISIBLE
            optionsContainer.visibility = View.GONE
            hintEmpty.visibility = View.GONE
            return
        }
        emptyView.visibility = View.GONE
        openButton.visibility = View.GONE
        optionsContainer.visibility = View.VISIBLE

        val density = resources.displayMetrics.density
        for (fav in favorites) {
            val cb = CheckBox(this)
            val label = listOf(fav.routeNo, fav.stopName)
                .filter { it.isNotBlank() }
                .joinToString(" · ")
                .ifBlank { fav.key }
            cb.text = label
            cb.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
            cb.setTextColor(ContextCompat.getColor(this, R.color.widget_ink))
            cb.isChecked = selectedKeys.contains(fav.key)
            cb.buttonTintList = ColorStateList.valueOf(ContextCompat.getColor(this, R.color.widget_primary))
            cb.setPadding(0, (6 * density).toInt(), 0, (6 * density).toInt())
            val lp = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            lp.topMargin = (2 * density).toInt()
            cb.layoutParams = lp
            cb.setOnCheckedChangeListener { _, checked ->
                if (checked) selectedKeys.add(fav.key) else selectedKeys.remove(fav.key)
            }
            optionsContainer.addView(cb)
        }
    }

    private fun buildRowsSpinner(currentMaxRows: Int) {
        val labels = ArrayList<String>()
        labels.add(getString(R.string.widget_config_auto))
        for (i in 1..5) labels.add(getString(R.string.widget_config_rows_n, i))
        val adapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, labels)
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        rowsSpinner.adapter = adapter
        val index = currentMaxRows.coerceIn(0, 5)
        rowsSpinner.setSelection(index, false)
    }

    private fun saveAndFinish() {
        val rows = rowsSpinner.selectedItemPosition.coerceIn(0, 5)
        val chosen = favorites.filter { selectedKeys.contains(it.key) }.map { it.key }
        // v2.12.40：全部唔揀唔再靜靜當成「全部收藏」（儲存空集合嘅原意係全部）；要顯示全部就全部勾選
        if (favorites.isNotEmpty() && chosen.isEmpty()) {
            android.widget.Toast.makeText(this, R.string.widget_config_need_pick, android.widget.Toast.LENGTH_SHORT).show()
            return
        }
        // 全選等同「全部收藏」，將來新增收藏都會自動顯示
        val stored = if (chosen.isEmpty() || chosen.size == favorites.size) emptyList() else chosen
        WidgetStore.saveConfig(this, appWidgetId, WidgetConfig(stored, rows, commuteSwitch.isChecked))
        // v2.12.43：如果呢個改動令所有小工具都唔再顯示出門教練，立即收起舊事件同通知
        try {
            BoardingManager.cancelStale(this, WidgetStore.getCommute(this), System.currentTimeMillis())
        } catch (e: Exception) { }

        try {
            WidgetRenderer.renderWidget(this, appWidgetId)
        } catch (e: Exception) {
            // ignore
        }
        WidgetRefreshScheduler.ensurePeriodic(this)
        WidgetRefreshScheduler.scheduleTick(this)
        // v2.12.48：儲存設定係明確用家操作，一律強制即時刷新，唔會被 onResume 啱啱觸發嘅 45 秒節流食咗。
        WidgetRefreshScheduler.scheduleImmediate(this, force = true)
        // v2.12.43：由關變開出門教練時要求通知權限（Android 13+；已授權會自動略過）
        if (!originalShowCommute && commuteSwitch.isChecked &&
            Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            try {
                finishAfterPermission = true
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                return
            } catch (e: Exception) {
                finishAfterPermission = false
            }
        }
        finishWithResult()
    }

    private fun finishWithResult() {
        val result = Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
        setResult(RESULT_OK, result)
        finish()
    }
}