package com.kefanlee.hongguoqingtiao

import android.content.Intent
import android.os.Build
import android.media.projection.MediaProjectionManager
import android.net.VpnService
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.OnBackPressedCallback
import androidx.core.view.isVisible
import com.google.android.material.bottomnavigation.BottomNavigationView
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.materialswitch.MaterialSwitch
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import java.net.InetAddress

class MainActivity : AppCompatActivity() {

    // 重装/升级后「无障碍已开启但服务未生效」的自动重绑：每次打开界面最多尝试一次
    private var accessibilityFixTried = false
    private var disclaimerDialog: android.app.Dialog? = null
    private var heroFloat: MotionEffects.FloatController? = null
    private var countAnimator: android.animation.ValueAnimator? = null
    private var todayCountAnimator: android.animation.ValueAnimator? = null
    private var displayedCount = -1
    private var displayedTodayCount = -1
    private var lastPillActive: Boolean? = null
    private var refreshServiceUi: (() -> Unit)? = null
    internal lateinit var updates: UpdateChecker
        private set

    // 广告拦截开关：系统 VPN 授权弹窗回来后继续开启
    private var switchAdBlock: MaterialSwitch? = null
    private var adBlockStatus: TextView? = null
    private var updatingAdBlockSwitch = false
    private var adBlockCheck: Job? = null

    private val vpnConsentLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode == RESULT_OK) {
                Prefs.setAdBlockEnabled(this, true)
                AdBlockVpnService.start(this)
                verifyAdBlockStarted()
            } else {
                Prefs.setAdBlockEnabled(this, false)
                setAdBlockSwitch(false)
                Toast.makeText(this, R.string.adblock_consent_denied, Toast.LENGTH_LONG).show()
            }
        }

    // Android 11 以下的屏幕截图授权（MediaProjection，授权一次即可常驻）
    private val captureAuthLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode == RESULT_OK && result.data != null) {
                // Android 10+ 系统强制要求：先启动 mediaProjection 前台服务，再建立捕捉
                try {
                    ContextCompat.startForegroundService(
                        this, Intent(this, CaptureService::class.java)
                    )
                } catch (_: Exception) {
                }
                val data = result.data!!
                val resultCode = result.resultCode
                Handler(Looper.getMainLooper()).postDelayed({
                    val ok = ScreenCapture.start(this, resultCode, data)
                    AdSkipService.appendLogExternal(
                        "屏幕截图授权结果: " +
                                if (ok) "成功，已就绪" else "失败：" + (ScreenCapture.lastError ?: "未知原因")
                    )
                    Toast.makeText(
                        this,
                        if (ok) {
                            getString(R.string.capture_auth_ok)
                        } else {
                            getString(
                                R.string.capture_start_fail_fmt,
                                ScreenCapture.lastError ?: "未知原因"
                            )
                        },
                        Toast.LENGTH_LONG
                    ).show()
                    refreshCaptureButton(findViewById(R.id.btnCaptureAuth))
                }, 500)
            } else {
                AdSkipService.appendLogExternal("屏幕截图授权被取消（未确认系统弹窗）")
                Toast.makeText(this, R.string.capture_auth_cancel, Toast.LENGTH_LONG).show()
                refreshCaptureButton(findViewById(R.id.btnCaptureAuth))
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        applySavedThemeMode()
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        applyHideFromRecents(Prefs.isHideFromRecentsEnabled(this))
        AdSkipService.loadSavedLogs(this)

        setupNavigation(savedInstanceState)
        updates = UpdateChecker(this).also { it.bind() }
        updates.startForegroundPolling()
        if (Prefs.isDisclaimerAccepted(this)) {
            if (intent?.getBooleanExtra(UpdateNotifier.EXTRA_CHECK_UPDATE, false) == true) {
                intent.removeExtra(UpdateNotifier.EXTRA_CHECK_UPDATE)
                updates.checkNow()
            } else if (savedInstanceState == null) {
                updates.checkOnLaunch()
            }
        }
        findViewById<TextView>(R.id.version).text =
            getString(R.string.version_label, BuildConfig.VERSION_NAME)
        val switchDarkMode = findViewById<MaterialSwitch>(R.id.switchDarkMode)
        val isNightNow = when (Prefs.getThemeMode(this)) {
            Prefs.THEME_DARK -> true
            Prefs.THEME_LIGHT -> false
            else -> (resources.configuration.uiMode and
                android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
                android.content.res.Configuration.UI_MODE_NIGHT_YES
        }
        switchDarkMode.isChecked = isNightNow
        switchDarkMode.setOnCheckedChangeListener { v, checked ->
            MotionEffects.hapticTick(v)
            val mode = if (checked) Prefs.THEME_DARK else Prefs.THEME_LIGHT
            Prefs.setThemeMode(this, mode)
            androidx.appcompat.app.AppCompatDelegate.setDefaultNightMode(
                if (checked) androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_YES
                else androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_NO
            )
        }
        val statusPill = findViewById<TextView>(R.id.statusPill)
        val stateText = findViewById<TextView>(R.id.stateText)
        val todayCountText = findViewById<TextView>(R.id.todayCountText)
        val countText = findViewById<TextView>(R.id.countText)
        val primary = findViewById<Button>(R.id.btnPrimary)
        val shortcut = findViewById<MaterialButton>(R.id.btnShortcut)
        val btnTestSwipe = findViewById<Button>(R.id.btnTestSwipe)
        val btnTogglePause = findViewById<MaterialButton>(R.id.btnTogglePause)
        val btnStopService = findViewById<MaterialButton>(R.id.btnStopService)
        val btnResetTargets = findViewById<Button>(R.id.btnResetTargets)
        val switchAuto = findViewById<MaterialSwitch>(R.id.switchAuto)
        val switchFeedback = findViewById<MaterialSwitch>(R.id.switchFeedback)
        val switchFastSkip = findViewById<MaterialSwitch>(R.id.switchFastSkip)
        val switchVisualFallback = findViewById<MaterialSwitch>(R.id.switchVisualFallback)
        heroFloat = MotionEffects.FloatController(findViewById(R.id.heroFruit))
        MotionEffects.attachPressBounce(
            primary, shortcut, btnTestSwipe, btnTogglePause, btnStopService,
            findViewById(R.id.rowAuto), findViewById(R.id.rowBlock),
            findViewById(R.id.btnQuickReport), findViewById(R.id.btnGitHubIssue),
            findViewById(R.id.btnCheckUpdate), findViewById(R.id.btnReleases)
        )
        if (savedInstanceState == null) {
            MotionEffects.animateStaggerEntrance(
                listOf(
                    findViewById(R.id.heroCard),
                    findViewById(R.id.shortcutRow),
                    findViewById(R.id.quickControlsPanel)
                )
            )
        }
        val btnCaptureAuth = findViewById<Button>(R.id.btnCaptureAuth)
        btnCaptureAuth.setOnClickListener {
            if (ScreenCapture.isReady) {
                // 已授权：当场测试截图
                Toast.makeText(this, "正在测试截图…", Toast.LENGTH_SHORT).show()
                Thread {
                    val bmp = ScreenCapture.captureLatest()
                    val err = ScreenCapture.lastError
                    runOnUiThread {
                        if (bmp != null) {
                            bmp.recycle()
                            Toast.makeText(this, R.string.capture_test_ok, Toast.LENGTH_LONG).show()
                        } else {
                            Toast.makeText(
                                this,
                                getString(R.string.capture_test_fail_fmt, err ?: "未知原因"),
                                Toast.LENGTH_LONG
                            ).show()
                        }
                    }
                }.start()
            } else {
                launchCaptureAuth()
            }
        }
        refreshCaptureButton(btnCaptureAuth)

        setupTimings()
        val targetsText = findViewById<TextView>(R.id.targetsText)
        val logView = findViewById<TextView>(R.id.logView)
        val btnViewLog = findViewById<Button>(R.id.btnViewLog)
        val btnClearLog = findViewById<Button>(R.id.btnClearLog)
        val btnShareLog = findViewById<Button>(R.id.btnShareLog)

        fun renderService() {
            val up = AdSkipService.running.value
            val unbound = !up && isAccessibilityEnabledInSystem()
            val active = up && switchAuto.isChecked
            statusPill.setText(when {
                unbound -> R.string.status_unbound
                !up -> R.string.status_off
                !active -> R.string.status_paused
                else -> R.string.status_on
            })
            statusPill.setBackgroundResource(if (active) R.drawable.bg_pill_on else R.drawable.bg_pill_off)
            statusPill.setTextColor(getColor(if (active) R.color.mint else R.color.amber))
            if (lastPillActive != null && lastPillActive != active) {
                MotionEffects.pulseView(statusPill)
            }
            lastPillActive = active
            btnTestSwipe.isEnabled = up
            btnTogglePause.isEnabled = up
            btnTogglePause.setText(if (active) R.string.btn_pause_service else R.string.btn_resume_service)
            btnTogglePause.setIconResource(if (active) R.drawable.ic_pause else R.drawable.ic_play)
            btnStopService.isEnabled = up
            primary.setText(when {
                unbound -> R.string.btn_accessibility_rebind
                !up -> R.string.btn_accessibility_off
                !active -> R.string.resume_auto
                else -> R.string.btn_open_target
            })
            shortcut.setText(if (up) R.string.btn_accessibility_on else R.string.btn_open_target)
            shortcut.setIconResource(if (up) R.drawable.ic_access else R.drawable.ic_play)
            stateText.text = when {
                unbound -> getString(R.string.state_unbound)
                !up -> getString(R.string.state_no_access)
                !active -> getString(R.string.state_paused)
                else -> when (AdSkipService.state.value) {
                    AdSkipService.State.MONITORING -> getString(R.string.state_monitoring)
                    AdSkipService.State.AD_FALLBACK -> getString(R.string.state_fallback)
                    AdSkipService.State.IDLE -> getString(R.string.state_idle)
                    AdSkipService.State.AD_COUNTDOWN -> {
                        val remaining = AdSkipService.countdownRemain.value
                        if (remaining < 0) getString(R.string.state_fallback)
                        else getString(R.string.state_countdown_fmt, remaining)
                    }
                }
            }
        }
        refreshServiceUi = ::renderService
        findViewById<Button>(R.id.btnHelp).setOnClickListener {
            SheetDialogs.show(
                context = this,
                title = getString(R.string.help_title),
                message = getString(R.string.help_message),
                primary = SheetDialogs.Action(getString(android.R.string.ok))
            )
        }
        findViewById<Button>(R.id.btnKeepAlive).setOnClickListener { showKeepAliveSheet() }
        val openRepo = View.OnClickListener { openRepository() }
        findViewById<View>(R.id.btnHomeRepo).setOnClickListener(openRepo)
        findViewById<View>(R.id.btnRepo).setOnClickListener(openRepo)
        findViewById<View>(R.id.homeFooter).setOnClickListener {
            showDisclaimerDialog(mandatory = false)
        }
        findViewById<Button>(R.id.btnDisclaimer).setOnClickListener {
            showDisclaimerDialog(mandatory = false)
        }
        switchAuto.isChecked = Prefs.isAutoSwipeEnabled(this)
        switchAuto.setOnCheckedChangeListener { v, checked ->
            MotionEffects.hapticTick(v)
            Prefs.setAutoSwipeEnabled(this, checked)
            renderService()
        }
        primary.setOnClickListener {
            when {
                !AdSkipService.running.value -> openAccessibility()
                !switchAuto.isChecked -> switchAuto.isChecked = true
                else -> openTargetApp()
            }
        }
        shortcut.setOnClickListener {
            if (AdSkipService.running.value) openAccessibility() else openTargetApp()
        }

        val feedbackAlphaBox = findViewById<View>(R.id.feedbackAlphaBox)
        val feedbackAlphaBar = findViewById<SeekBar>(R.id.feedbackAlphaBar)
        val feedbackAlphaLabel = findViewById<TextView>(R.id.feedbackAlphaLabel)
        fun renderFeedbackAlphaState(enabled: Boolean) {
            feedbackAlphaBar.isEnabled = enabled
            feedbackAlphaBox.alpha = if (enabled) 1f else 0.42f
        }
        val initialAlpha = Prefs.getFeedbackBtnAlphaPercent(this)
        feedbackAlphaBar.progress = (initialAlpha / 5).coerceIn(0, 20)
        feedbackAlphaLabel.text = getString(R.string.feedback_alpha_value, initialAlpha)
        feedbackAlphaBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar, progress: Int, fromUser: Boolean) {
                val pct = progress * 5
                feedbackAlphaLabel.text = getString(R.string.feedback_alpha_value, pct)
                if (fromUser) {
                    Prefs.setFeedbackBtnAlphaPercent(this@MainActivity, pct)
                    AdSkipService.updateFeedbackAlpha(this@MainActivity)
                }
            }
            override fun onStartTrackingTouch(bar: SeekBar) = Unit
            override fun onStopTrackingTouch(bar: SeekBar) = Unit
        })

        switchFeedback.isChecked = Prefs.isFeedbackButtonEnabled(this)
        renderFeedbackAlphaState(switchFeedback.isChecked)
        switchFeedback.setOnCheckedChangeListener { v, checked ->
            MotionEffects.hapticTick(v)
            Prefs.setFeedbackButtonEnabled(this, checked)
            renderFeedbackAlphaState(checked)
        }

        switchFastSkip.isChecked = Prefs.isFastSkipEnabled(this)
        updateTimingControlsEnabled(switchFastSkip.isChecked)
        switchFastSkip.setOnCheckedChangeListener { v, checked ->
            MotionEffects.hapticTick(v)
            Prefs.setFastSkipEnabled(this, checked)
            updateTimingControlsEnabled(checked)
        }

        switchVisualFallback.isChecked = Prefs.isVisualAdFallbackEnabled(this)
        switchVisualFallback.setOnCheckedChangeListener { v, checked ->
            MotionEffects.hapticTick(v)
            Prefs.setVisualAdFallbackEnabled(this, checked)
        }

        val switchHideRecents = findViewById<MaterialSwitch>(R.id.switchHideRecents)
        switchHideRecents.isChecked = Prefs.isHideFromRecentsEnabled(this)
        switchHideRecents.setOnCheckedChangeListener { v, checked ->
            MotionEffects.hapticTick(v)
            Prefs.setHideFromRecentsEnabled(this, checked)
            applyHideFromRecents(checked)
        }

        val switchKeepAliveNotify = findViewById<MaterialSwitch>(R.id.switchKeepAliveNotify)
        switchKeepAliveNotify.isChecked = Prefs.isKeepAliveNotificationEnabled(this)
        switchKeepAliveNotify.setOnCheckedChangeListener { v, checked ->
            MotionEffects.hapticTick(v)
            Prefs.setKeepAliveNotificationEnabled(this, checked)
            if (checked && Build.VERSION.SDK_INT >= 33 &&
                checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) !=
                android.content.pm.PackageManager.PERMISSION_GRANTED
            ) {
                keepAliveNotifyPermission.launch(android.Manifest.permission.POST_NOTIFICATIONS)
            } else {
                KeepAliveService.sync(this)
            }
        }

        // ---- 广告请求拦截（本地 VPN + DNS 过滤）----
        val switchAdBlockView = findViewById<MaterialSwitch>(R.id.switchAdBlock)
        val adBlockStatusView = findViewById<TextView>(R.id.adBlockStatus)
        findViewById<View>(R.id.rowAuto).setOnClickListener { switchAuto.performClick() }
        findViewById<View>(R.id.rowBlock).setOnClickListener { switchAdBlockView.performClick() }
        switchAdBlock = switchAdBlockView
        adBlockStatus = adBlockStatusView
        updatingAdBlockSwitch = true
        switchAdBlockView.isChecked = Prefs.isAdBlockEnabled(this)
        updatingAdBlockSwitch = false
        switchAdBlockView.setOnCheckedChangeListener { _, checked ->
            if (updatingAdBlockSwitch) return@setOnCheckedChangeListener
            if (checked) enableAdBlock() else disableAdBlock()
        }
        findViewById<Button>(R.id.btnAdBlockTest).setOnClickListener { testAdBlock() }
        findViewById<Button>(R.id.btnAdBlockDomains).setOnClickListener {
            showAdBlockDomainsDialog()
        }

        btnTogglePause.setOnClickListener {
            if (!AdSkipService.running.value) {
                Toast.makeText(this, R.string.toast_service_not_running, Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            switchAuto.isChecked = !switchAuto.isChecked
        }
        btnStopService.setOnClickListener {
            if (AdSkipService.requestDisableSelf()) {
                Toast.makeText(this, R.string.service_stopped_toast, Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(this, R.string.toast_service_not_running, Toast.LENGTH_SHORT).show()
            }
        }
        findViewById<Button>(R.id.btnEmailFeedback).setOnClickListener { openEmailFeedback() }
        findViewById<Button>(R.id.btnGitHubIssue).setOnClickListener { openGitHubIssuePage() }
        // 一键生成截图反馈：与红果内悬浮反馈点同一流程，界面里随时可触发
        findViewById<Button>(R.id.btnQuickReport).setOnClickListener {
            when {
                AdSkipService.requestFeedback() ->
                    Toast.makeText(this, R.string.quick_report_started, Toast.LENGTH_SHORT).show()
                AdSkipService.running.value != true ->
                    Toast.makeText(this, R.string.quick_report_no_service, Toast.LENGTH_LONG).show()
                else ->
                    Toast.makeText(this, R.string.quick_report_busy, Toast.LENGTH_SHORT).show()
            }
        }

        refreshTargetsText(targetsText)
        btnResetTargets.setOnClickListener {
            Prefs.setTargetPackages(this, Prefs.DEFAULT_TARGETS)
            refreshTargetsText(targetsText)
            Toast.makeText(this, R.string.targets_literal, Toast.LENGTH_SHORT).show()
        }

        btnTestSwipe.setOnClickListener {
            if (!AdSkipService.requestTestSwipe()) {
                Toast.makeText(this, R.string.toast_service_not_running, Toast.LENGTH_SHORT).show()
            }
        }
        logView.setOnClickListener { showFullLogDialog() }
        btnViewLog.setOnClickListener { showFullLogDialog() }
        btnClearLog.setOnClickListener { AdSkipService.clearLogs(this) }
        btnShareLog.setOnClickListener { shareLogs() }

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    combine(AdSkipService.running, AdSkipService.state, AdSkipService.countdownRemain) { _, _, _ ->
                        Unit
                    }.collect { renderService() }
                }
                launch {
                    AdSkipService.todaySkipCount.collect {
                        val savedToday = if (AdSkipService.running.value) it else Prefs.getTodaySkipCount(this@MainActivity)
                        todayCountText.textSize = when (savedToday.toString().length) {
                            in 1..3 -> 48f
                            in 4..5 -> 34f
                            else -> 24f
                        }
                        todayCountAnimator?.cancel()
                        todayCountAnimator = MotionEffects.animateCount(todayCountText, displayedTodayCount, savedToday) { v ->
                            getString(R.string.count_text, v)
                        }
                        displayedTodayCount = savedToday
                    }
                }
                launch {
                    AdSkipService.skipCount.collect {
                        val savedCount = if (AdSkipService.running.value) it else Prefs.getSkipCount(this@MainActivity)
                        countAnimator?.cancel()
                        countAnimator = MotionEffects.animateCount(countText, displayedCount, savedCount) { v ->
                            getString(R.string.count_text, v)
                        }
                        displayedCount = savedCount
                    }
                }
                launch {
                    AdSkipService.logs.collect { list ->
                        logView.text = list.takeLast(10).reversed().joinToString("\n")
                            .ifEmpty { getString(R.string.log_empty) }
                        btnViewLog.text = getString(
                            R.string.btn_view_log_fmt,
                            list.size,
                            AdSkipService.MAX_LOG_ENTRIES
                        )
                        btnViewLog.isEnabled = list.isNotEmpty()
                        btnClearLog.isEnabled = list.isNotEmpty()
                        btnShareLog.isEnabled = list.isNotEmpty()
                    }
                }
                launch {
                    AdBlockState.running.collect { running ->
                        if (!running && !Prefs.isAdBlockEnabled(this@MainActivity)) setAdBlockSwitch(false)
                        renderAdBlockStatus()
                    }
                }
                launch { AdBlockState.blockedCount.collect { renderAdBlockStatus() } }
                launch { AdBlockState.recent.collect { renderAdBlockStatus() } }
            }
        }
    }

    private fun setupNavigation(saved: Bundle?) {
        val column = findViewById<View>(R.id.contentColumn)
        val maxWidth = (620 * resources.displayMetrics.density).toInt()
        if (resources.displayMetrics.widthPixels > maxWidth) column.layoutParams.width = maxWidth
        val navigation = findViewById<BottomNavigationView>(R.id.navigation)
        val titles = mapOf(
            R.id.navHome to R.string.app_name,
            R.id.navRules to R.string.section_settings,
            R.id.navTools to R.string.nav_tools
        )
        val pages = mapOf(
            R.id.navHome to findViewById<ScrollView>(R.id.pageHome),
            R.id.navRules to findViewById<ScrollView>(R.id.pageRules),
            R.id.navTools to findViewById<ScrollView>(R.id.pageTools)
        )
        val backToHome = object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (navigation.selectedItemId != R.id.navHome) {
                    navigation.selectedItemId = R.id.navHome
                } else if (Prefs.isHideFromRecentsEnabled(this@MainActivity)) {
                    finishAndRemoveTask()
                } else {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                    isEnabled = true
                }
            }
        }
        onBackPressedDispatcher.addCallback(this, backToHome)
        var currentPageId = -1
        fun select(id: Int, animate: Boolean) {
            if (animate && currentPageId != id) {
                MotionEffects.animateTitleSwap(findViewById(R.id.pageTitle), titles.getValue(id))
            } else {
                findViewById<TextView>(R.id.pageTitle).setText(titles.getValue(id))
            }
            pages.forEach { (key, page) ->
                val show = key == id
                page.isVisible = show
                if (show && animate && currentPageId != id) {
                    MotionEffects.animatePageEnter(page)
                }
            }
            currentPageId = id
        }
        navigation.setOnItemSelectedListener {
            select(it.itemId, animate = true)
            true
        }
        navigation.setOnItemReselectedListener { pages.getValue(it.itemId).smoothScrollTo(0, 0) }
        val start = saved?.getInt("selectedPage", R.id.navHome) ?: R.id.navHome
        if (navigation.selectedItemId == start) select(start, animate = false) else navigation.selectedItemId = start
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putInt("selectedPage", findViewById<BottomNavigationView>(R.id.navigation).selectedItemId)
        super.onSaveInstanceState(outState)
    }

    private fun shareLogs() {
        val text = AdSkipService.logs.value.takeLast(AdSkipService.MAX_LOG_ENTRIES).reversed().joinToString("\n")
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, getString(R.string.log_share_title))
            putExtra(Intent.EXTRA_TEXT, text.ifEmpty { getString(R.string.log_empty) })
        }
        startActivity(Intent.createChooser(send, getString(R.string.btn_share_log)))
    }

    private fun showFullLogDialog() {
        val list = AdSkipService.logs.value.takeLast(AdSkipService.MAX_LOG_ENTRIES)
        if (list.isEmpty()) {
            Toast.makeText(this, R.string.log_empty, Toast.LENGTH_SHORT).show()
            return
        }
        val content = list.reversed().joinToString("\n")
        SheetDialogs.show(
            context = this,
            title = getString(R.string.log_dialog_title_fmt, list.size, AdSkipService.MAX_LOG_ENTRIES),
            message = content,
            monospace = true,
            selectable = true,
            primary = SheetDialogs.Action(getString(R.string.btn_copy_log)) {
                val cm = getSystemService(android.content.ClipboardManager::class.java)
                cm?.setPrimaryClip(android.content.ClipData.newPlainText("logs", content))
                Toast.makeText(this, R.string.log_copied, Toast.LENGTH_SHORT).show()
            },
            secondary = SheetDialogs.Action(getString(R.string.btn_share_log)) { shareLogs() },
            tertiary = SheetDialogs.Action(getString(android.R.string.ok))
        )
    }

    private fun showKeepAliveSheet() {
        val pm = getSystemService(android.os.PowerManager::class.java)
        val ignoring = pm?.isIgnoringBatteryOptimizations(packageName) == true
        SheetDialogs.show(
            context = this,
            title = getString(R.string.keep_alive_title),
            subtitle = getString(if (ignoring) R.string.keep_alive_status_on else R.string.keep_alive_status_off),
            message = getString(R.string.keep_alive_message),
            primary = SheetDialogs.Action(getString(R.string.btn_ignore_battery)) {
                if (ignoring) {
                    Toast.makeText(this, R.string.battery_already_ignored, Toast.LENGTH_SHORT).show()
                } else {
                    openBatteryOptimization()
                }
            },
            secondary = SheetDialogs.Action(getString(R.string.btn_app_settings)) { openAppDetails() },
            tertiary = SheetDialogs.Action(getString(android.R.string.ok))
        )
    }

    @android.annotation.SuppressLint("BatteryLife")
    private fun openBatteryOptimization() {
        val direct = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
            data = android.net.Uri.parse("package:$packageName")
        }
        try {
            startActivity(direct)
        } catch (_: Exception) {
            runCatching { startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
                .onFailure { openAppDetails() }
        }
    }

    private fun openAppDetails() {
        runCatching {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = android.net.Uri.parse("package:$packageName")
            })
        }
    }

    private fun openEmailFeedback() {
        val recentLogs = AdSkipService.logs.value.takeLast(30).reversed().joinToString("\n")
        val body = buildString {
            appendLine("版本：v${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
            appendLine("设备：${Build.MANUFACTURER} ${Build.MODEL} / Android ${Build.VERSION.RELEASE}")
            appendLine("问题描述：（请在此补充）")
            if (recentLogs.isNotBlank()) {
                appendLine()
                appendLine("-- 最近运行日志 --")
                appendLine(recentLogs)
            }
        }
        runCatching {
            val cm = getSystemService(android.content.ClipboardManager::class.java)
            cm?.setPrimaryClip(android.content.ClipData.newPlainText("feedback", body))
        }
        val intent = Intent(Intent.ACTION_SENDTO, android.net.Uri.parse("mailto:${GitHubReleases.FEEDBACK_EMAIL}")).apply {
            putExtra(Intent.EXTRA_EMAIL, arrayOf(GitHubReleases.FEEDBACK_EMAIL))
            putExtra(Intent.EXTRA_SUBJECT, "[轻跃反馈] v${BuildConfig.VERSION_NAME}")
            putExtra(Intent.EXTRA_TEXT, body)
        }
        try {
            startActivity(intent)
        } catch (_: Exception) {
            Toast.makeText(this, R.string.feedback_no_email_app, Toast.LENGTH_LONG).show()
        }
    }

    private fun openGitHubIssuePage() {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(GitHubReleases.ISSUES_URL)))
        } catch (_: Exception) {
            Toast.makeText(this, R.string.update_no_browser, Toast.LENGTH_LONG).show()
        }
    }

    private fun openRepository() {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(GitHubReleases.REPO_URL)))
        } catch (_: Exception) {
            Toast.makeText(this, R.string.update_no_browser, Toast.LENGTH_LONG).show()
        }
    }

    private fun openAccessibility() {
        Toast.makeText(this, R.string.status_check, Toast.LENGTH_LONG).show()
        startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
    }

    private fun setupTimings() {
        // One step per selectable value, also for keyboard and accessibility actions.
        fun bind(barId: Int, labelId: Int, initial: Int, label: (Int) -> String, save: (Int) -> Unit) {
            val bar = findViewById<SeekBar>(barId)
            val value = findViewById<TextView>(labelId)
            bar.progress = initial
            value.text = label(bar.progress)
            bar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar, progress: Int, fromUser: Boolean) {
                    value.text = label(progress)
                    if (fromUser) save(progress)
                }
                override fun onStartTrackingTouch(bar: SeekBar) = Unit
                override fun onStopTrackingTouch(bar: SeekBar) = Unit
            })
        }
        bind(R.id.delayBar, R.id.delayLabel, (Prefs.getExtraDelayMs(this) / 50).coerceIn(0, 20),
            { getString(R.string.delay_value, it * 50) }, { Prefs.setExtraDelayMs(this, it * 50) })
        val fallbackInitial = ((Prefs.getFallbackWaitMs(this) - 200) / 100).coerceIn(0, 48)
        bind(R.id.fallbackBar, R.id.fallbackLabel, fallbackInitial,
            {
                val ms = (it + 2) * 100
                if (ms % 1000 == 0) getString(R.string.fallback_value, ms / 1000)
                else getString(R.string.tenths_seconds, ms / 1000, (ms % 1000) / 100)
            }, { Prefs.setFallbackWaitMs(this, (it + 2) * 100) })
    }

    private fun updateTimingControlsEnabled(fastSkip: Boolean) {
        val box = findViewById<View>(R.id.manualTimingsBox)
        val delayBar = findViewById<SeekBar>(R.id.delayBar)
        val fallbackBar = findViewById<SeekBar>(R.id.fallbackBar)
        val delayLabel = findViewById<TextView>(R.id.delayLabel)
        val fallbackLabel = findViewById<TextView>(R.id.fallbackLabel)
        val manual = !fastSkip
        delayBar.isEnabled = manual
        fallbackBar.isEnabled = manual
        box.alpha = if (manual) 1f else 0.42f
        if (fastSkip) {
            delayLabel.setText(R.string.fast_skip_override)
            fallbackLabel.setText(R.string.fast_skip_override)
        } else {
            delayLabel.text = getString(R.string.delay_value, delayBar.progress * 50)
            val ms = (fallbackBar.progress + 2) * 100
            fallbackLabel.text = if (ms % 1000 == 0) getString(R.string.fallback_value, ms / 1000)
            else getString(R.string.tenths_seconds, ms / 1000, (ms % 1000) / 100)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (Prefs.isDisclaimerAccepted(this) &&
            intent.getBooleanExtra(UpdateNotifier.EXTRA_CHECK_UPDATE, false)
        ) {
            intent.removeExtra(UpdateNotifier.EXTRA_CHECK_UPDATE)
            updates.checkNow()
        }
    }

    private fun applySavedThemeMode() {
        when (Prefs.getThemeMode(this)) {
            Prefs.THEME_DARK -> androidx.appcompat.app.AppCompatDelegate.setDefaultNightMode(
                androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_YES
            )
            Prefs.THEME_LIGHT -> androidx.appcompat.app.AppCompatDelegate.setDefaultNightMode(
                androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_NO
            )
        }
    }

    override fun onResume() {
        super.onResume()
        applyHideFromRecents(Prefs.isHideFromRecentsEnabled(this))
        heroFloat?.start()
        if (!Prefs.isDisclaimerAccepted(this)) {
            showDisclaimerDialog(mandatory = true)
            return
        }
        updates.checkOnOpen()
        refreshTargetsText(findViewById(R.id.targetsText))
        refreshCaptureButton(findViewById(R.id.btnCaptureAuth))
        refreshServiceUi?.invoke()
        checkAccessibilityAlive()
        // 广告拦截：从通知栏停止后同步开关；服务被系统回收则静默重启（已授权时）
        updatingAdBlockSwitch = true
        switchAdBlock?.isChecked = Prefs.isAdBlockEnabled(this)
        updatingAdBlockSwitch = false
        if (!AdBlockState.running.value) AdBlockState.load(this)
        renderAdBlockStatus()
        if (Prefs.isAdBlockEnabled(this) && !AdBlockState.running.value &&
            VpnService.prepare(this) == null
        ) {
            AdBlockVpnService.start(this)
        }
    }

    override fun onPause() {
        applyHideFromRecents(Prefs.isHideFromRecentsEnabled(this))
        heroFloat?.stop()
        super.onPause()
    }

    override fun onDestroy() {
        countAnimator?.cancel()
        todayCountAnimator?.cancel()
        heroFloat?.stop()
        disclaimerDialog?.dismiss()
        super.onDestroy()
    }

    private fun showDisclaimerDialog(mandatory: Boolean) {
        if (disclaimerDialog?.isShowing == true) return
        disclaimerDialog = if (mandatory) {
            SheetDialogs.show(
                context = this,
                title = getString(R.string.disclaimer_title),
                message = getString(R.string.disclaimer_message),
                cancelable = false,
                primary = SheetDialogs.Action(getString(R.string.disclaimer_agree)) {
                    Prefs.setDisclaimerAccepted(this, true)
                    disclaimerDialog = null
                    updates.checkOnLaunch()
                    checkAccessibilityAlive()
                },
                secondary = SheetDialogs.Action(getString(R.string.disclaimer_disagree)) {
                    disclaimerDialog = null
                    finishAffinity()
                }
            )
        } else {
            SheetDialogs.show(
                context = this,
                title = getString(R.string.disclaimer_title),
                message = getString(R.string.disclaimer_message),
                primary = SheetDialogs.Action(getString(android.R.string.ok))
            )
        }
    }

    private fun isAccessibilityEnabledInSystem(): Boolean =
        Settings.Secure.getString(
            contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        )?.contains(packageName) == true

    /**
     * 绝不对无障碍服务调用 COMPONENT_ENABLED_STATE_DISABLED（Android 12+/鸿蒙/MIUI 会因此直接清除
     * 系统无障碍授权，导致用户刚打开返回 App 就被自己弄失效，必须反复开-关-开）。
     * 仅在返回前台 1.5 秒后仍出现「系统显示已开启但服务未绑定」时轻提示一次。
     */
    private fun checkAccessibilityAlive() {
        val comp = android.content.ComponentName(this, AdSkipService::class.java)
        val pm = packageManager
        // 若旧版本遗留了组件被禁用状态，先静默恢复启用
        if (runCatching { pm.getComponentEnabledSetting(comp) }.getOrNull() ==
            android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DISABLED
        ) {
            runCatching {
                pm.setComponentEnabledSetting(
                    comp,
                    android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                    android.content.pm.PackageManager.DONT_KILL_APP
                )
            }
        }
        if (!isAccessibilityEnabledInSystem() || AdSkipService.running.value) return
        if (accessibilityFixTried) return
        accessibilityFixTried = true
        Handler(Looper.getMainLooper()).postDelayed({
            if (isFinishing || isDestroyed) return@postDelayed
            refreshServiceUi?.invoke()
            if (isAccessibilityEnabledInSystem() && !AdSkipService.running.value) {
                AdSkipService.appendLogExternal("无障碍开关已开但系统尚未绑定服务，如未生效请重新开关一次")
                Toast.makeText(this, R.string.a11y_rebind_failed_hint, Toast.LENGTH_LONG).show()
            }
        }, 1500L)
    }

    private fun launchCaptureAuth() {
        val mgr = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        captureAuthLauncher.launch(mgr.createScreenCaptureIntent())
    }

    private fun refreshCaptureButton(btn: Button) {
        btn.isVisible = ScreenCapture.needed()
        if (!btn.isVisible) return
        btn.text = getString(
            if (ScreenCapture.isReady) R.string.capture_ready_test else R.string.btn_capture_auth
        )
    }

    private fun refreshTargetsText(tv: TextView) {
        val names = Prefs.getTargetPackages(this).sorted().joinToString("、") { friendlyAppName(it) }
        tv.text = getString(R.string.targets_value, names)
    }

    /** 监测应用的友好名称（界面展示用；未知包名原样显示） */
    private fun friendlyAppName(pkg: String): String = when (pkg) {
        Prefs.DEFAULT_TARGET -> "某果短剧"
        Prefs.TARGET_MANJU -> "某果免费漫剧"
        else -> pkg
    }

    private fun openTargetApp() {
        // 优先红果短剧，其次红果免费漫剧；监测列表可能含历史遗留项，绝不能取"第一个"
        val targets = linkedSetOf(Prefs.DEFAULT_TARGET, Prefs.TARGET_MANJU).apply {
            addAll(Prefs.getTargetPackages(this@MainActivity))
        }
        for (pkg in targets) {
            if (launchPackage(pkg)) return
        }
        Toast.makeText(
            this,
            getString(R.string.no_target),
            Toast.LENGTH_LONG
        ).show()
    }

    /**
     * 双保险拉起：
     * ① 标准入口（getLaunchIntentForPackage）；
     * ② 失败则用"显式包名直启"（不依赖包可见性查询，绕过部分新系统的限制）。
     */
    private fun launchPackage(pkg: String): Boolean {
        try {
            packageManager.getLaunchIntentForPackage(pkg)?.let {
                startActivity(it)
                return true
            }
        } catch (_: Exception) {
        }
        return try {
            startActivity(
                Intent(Intent.ACTION_MAIN).apply {
                    addCategory(Intent.CATEGORY_LAUNCHER)
                    setPackage(pkg)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            )
            true
        } catch (_: Exception) {
            false
        }
    }

    // ------------------------------------------------------------ 广告请求拦截

    private fun setAdBlockSwitch(on: Boolean) {
        updatingAdBlockSwitch = true
        switchAdBlock?.isChecked = on
        updatingAdBlockSwitch = false
    }

    private fun renderAdBlockStatus() {
        val tv = adBlockStatus ?: return
        val enabled = Prefs.isAdBlockEnabled(this)
        val active = enabled && AdBlockState.running.value
        findViewById<TextView>(R.id.adBlockDetail).text = when {
            active -> getString(R.string.block_count, AdBlockState.blockedCount.value)
            enabled -> getString(R.string.block_paused_vpn)
            else -> getString(R.string.block_detail)
        }
        val latest = AdBlockState.recent.value.firstOrNull()
        tv.text = when {
            !enabled -> getString(R.string.adblock_status_off)
            !active -> getString(R.string.adblock_status_waiting)
            latest == null -> getString(R.string.adblock_status_on_none)
            else -> getString(
                R.string.adblock_status_on_fmt,
                AdBlockState.blockedCount.value,
                latest
            )
        }
    }

    /** 打开开关：先申请系统 VPN 授权，授权通过后启动本地过滤服务 */
    private fun enableAdBlock() {
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermission.launch(android.Manifest.permission.POST_NOTIFICATIONS)
        } else {
            prepareVpn()
        }
    }

    private val notificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { prepareVpn() }

    private val keepAliveNotifyPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { KeepAliveService.sync(this) }

    private fun applyHideFromRecents(hide: Boolean) {
        val am = getSystemService(android.app.ActivityManager::class.java) ?: return
        runCatching { am.appTasks.forEach { it.setExcludeFromRecents(hide) } }
    }

    private fun prepareVpn() {
        val prep = try {
            VpnService.prepare(this)
        } catch (_: Exception) {
            null
        }
        if (prep != null) {
            try {
                vpnConsentLauncher.launch(prep)
            } catch (_: Exception) {
                Prefs.setAdBlockEnabled(this, false)
                setAdBlockSwitch(false)
                Toast.makeText(this, R.string.adblock_start_fail, Toast.LENGTH_LONG).show()
            }
        } else {
            Prefs.setAdBlockEnabled(this, true)
            AdBlockVpnService.start(this)
            renderAdBlockStatus()
            verifyAdBlockStarted()
        }
    }

    private fun disableAdBlock() {
        adBlockCheck?.cancel()
        Prefs.setAdBlockEnabled(this, false)
        AdBlockVpnService.stop(this)
        renderAdBlockStatus()
    }

    /** 启动后 3 秒自检：VPN 没建立成功（被其他 VPN 占用/系统拒绝）就把开关恢复 */
    private fun verifyAdBlockStarted() {
        adBlockCheck?.cancel()
        adBlockCheck = lifecycleScope.launch {
            delay(3000)
            if (!Prefs.isAdBlockEnabled(this@MainActivity)) return@launch
            if (!AdBlockState.running.value) {
                Prefs.setAdBlockEnabled(this@MainActivity, false)
                setAdBlockSwitch(false)
                Toast.makeText(this@MainActivity, R.string.adblock_start_fail, Toast.LENGTH_LONG).show()
            }
            renderAdBlockStatus()
        }
    }

    /** 测试：广告域名应解析失败、内容域名应正常解析 */
    private fun testAdBlock() {
        if (!AdBlockState.running.value) {
            Toast.makeText(this, R.string.adblock_test_not_running, Toast.LENGTH_LONG).show()
            return
        }
        Toast.makeText(this, R.string.adblock_test_running, Toast.LENGTH_SHORT).show()
        Thread {
            val probe = "probe-${System.currentTimeMillis()}.ad.zijieapi.com"
            val adBlocked = try {
                val addrs = InetAddress.getAllByName(probe)
                addrs.isEmpty() || addrs.all { it.isAnyLocalAddress }
            } catch (_: Exception) {
                true // NXDOMAIN 也说明拦截生效
            }
            val contentOk = try {
                val addrs = InetAddress.getAllByName("api.fqnovel.com")
                addrs.isNotEmpty() && addrs.none { it.isAnyLocalAddress }
            } catch (_: Exception) {
                false
            }
            runOnUiThread {
                val msg = when {
                    !adBlocked -> getString(R.string.adblock_test_fail, "广告域名仍可解析")
                    !contentOk -> getString(R.string.adblock_test_content_fail)
                    else -> getString(R.string.adblock_test_ok)
                }
                Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
            }
        }.start()
    }

    /** 自定义拦截名单 + 清零统计 */
    private fun showAdBlockDomainsDialog() {
        val dialog = BottomSheetDialog(this)
        val view = layoutInflater.inflate(R.layout.sheet_domains, null)
        val et = view.findViewById<EditText>(R.id.domainsEdit)
        et.setText(Prefs.getCustomAdDomains(this).sorted().joinToString("\n"))
        view.findViewById<TextView>(R.id.domainsSubtitle).text =
            getString(R.string.adblock_domains_builtin_fmt, AdDomains.BUILT_IN_RULE_COUNT)
        view.findViewById<Button>(R.id.btnDomainsSave).setOnClickListener {
            val list = et.text.toString()
                .split('\n', ',', '，', ';', '；')
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .toSet()
            Prefs.setCustomAdDomains(this, list)
            AdBlockVpnService.reloadCustomDomains(this)
            Toast.makeText(this, R.string.toast_saved, Toast.LENGTH_SHORT).show()
            dialog.dismiss()
        }
        view.findViewById<Button>(R.id.btnDomainsReset).setOnClickListener {
            AdBlockState.reset(this)
            renderAdBlockStatus()
            Toast.makeText(this, R.string.adblock_count_reset_done, Toast.LENGTH_SHORT).show()
            dialog.dismiss()
        }
        view.findViewById<Button>(R.id.btnDomainsCancel).setOnClickListener { dialog.dismiss() }
        dialog.setContentView(view)
        dialog.behavior.apply {
            maxWidth = (520 * resources.displayMetrics.density).toInt()
            state = BottomSheetBehavior.STATE_EXPANDED
            skipCollapsed = true
        }
        dialog.setOnShowListener {
            val sheet = dialog.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)
            sheet?.setBackgroundColor(android.graphics.Color.TRANSPARENT)
        }
        dialog.show()
    }
}
