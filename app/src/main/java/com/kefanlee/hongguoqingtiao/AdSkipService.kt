package com.kefanlee.hongguoqingtiao

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 红果在前台时合并窗口变化、滚动事件和定时扫描，在本机读取可见文字及控件布局。
 * 根据倒计时、跳过按钮、播放器和推广卡片判断上滑时机。每次重试前重新核对页面。
 * 识别无需截图。仅在用户主动反馈时抓取画面。
 */
class AdSkipService : AccessibilityService() {

    enum class State { IDLE, MONITORING, AD_COUNTDOWN, AD_FALLBACK }
    enum class FeedbackChannel { EMAIL, SHARE, GITHUB_ISSUE }

    companion object {
        /**
         * 倒计时提示特征，两种文案都要认：
         *   平板端「3秒后可继续上滑观看短剧」、手机端「5s 后可继续上滑观看」（拉丁字母 s）。
         * 若红果短剧更新后文案变化导致识别失效，改这一行即可。
         */
        val COUNTDOWN_REGEX = Regex("""(\d+)\s*[秒sS]\s*后[^0-9]{0,12}?(上滑|滑动|继续|观看|跳过|关闭|自动|播放|进入|下一集|解锁|可滑)""")

        /**
         * 「广告」角标上的剩余秒数（备用特征）。两种写法都要认：
         * 带单位「广告 15s」、不带单位「广告 15」（部分横屏/竖屏视频广告只显示纯数字）。
         * 严格限定整段文字形态与数值上限（≤90），避免把「广告 100 元」等误判成秒数。
         */
        val CHIP_COUNTDOWN_REGEX = Regex("""广告(\d{1,2})[sS秒]?""")

        private val SKIP_BUTTON = Regex(
            """^(?:(?:直接|点击)?跳过(?:此?广告)?(?:[|｜·]?\d{1,2}[sS秒]?)?|\d{1,2}[sS秒]?[|｜·]?跳过(?:此?广告)?|关闭此?广告)$"""
        )
        private val SKIP_BUTTON_IDS = setOf(
            "tt_splash_skip_btn",
            "tt_video_ad_close",
            "tt_video_ad_close_layout",
            "tt_insert_dislike_icon_img",
            "tt_top_dislike"
        )

        /**
         * 倒计时尾部文案（不含数字），用于「数字与文案被渲染成两个独立节点」的广告布局。
         * 例：数字节点「5s」+ 文案节点「后可继续上滑观看」/「秒后可继续上滑观看短剧」。
         * 与数字节点就近配对成功后即可得到真实剩余秒数。
         */
        val COUNTDOWN_TAIL_REGEX = Regex("""^(?:[秒sS]\s*)?后[^0-9]{0,12}?(上滑|滑动|继续|观看|跳过|关闭|自动|播放|进入|下一集|解锁|可滑)""")

        /** 纯数字节点（拆分布局中倒计时秒数单独成节点，如「5」「5s」） */
        val COUNTDOWN_NUMBER_REGEX = Regex("""^\s*(\d{1,3})\s*[sS秒]?\s*$""")

        /**
         * 「上滑继续观看短剧」「上滑观看下一集」等无数字的解锁提示：
         * 红果在广告可跳过时显示，出现即说明现在就能上滑（无倒计时广告的可靠信号）。
         * 必须以「上滑」开头：锁定期文案「N秒后可继续上滑观看短剧」也含「上滑观看」，
         * 但以「N秒后」开头，用锚定开头来区分；「上滑查看详情」（进商城）不匹配。
         */
        private val UNLOCK_HINT_REGEX = Regex(
            """^[↑︿∧^⌃▲△⇧⬆⇡>›》»]*(?:向?上(?:滑动?|划)|滑动)(?:可)?(?:继续(?:观?看)?(?:短剧|漫剧|下一集|下集|剧集|视频)?|观?看(?:短剧|漫剧|下一集|下集|视频)|进入下一集|下一集|下集)[↑︿∧^⌃▲△⇧⬆⇡>›》»!！。.]*$|^[↑︿∧^⌃▲△⇧⬆⇡>›》»]*可(?:继续)?向?上(?:滑动?|划)(?:观?看(?:短剧|漫剧|下一集|下集|视频)?)?[↑︿∧^⌃▲△⇧⬆⇡>›》»!！。.]*$"""
        )

        /** 红果拒绝滑动时的提示「倒计时结束后即可滑动」：出现说明仍在锁定期，应顺延重试 */
        val LOCKED_TOAST_REGEX = Regex("""倒计时结束后""")

        /** 直播购物类广告的特征文字（无「广告」角标、无倒计时）：直播中/讲解中/已售N件/点击进入直播间 */
        val LIVE_AD_REGEX = Regex("""直播中|正在直播|讲解中|已售\s*\d+|(?:点击)?(?:进入|去)直播间|进直播间""")

        /** 游戏类广告的特征按钮：点击进入游戏/点击试玩 等（仅作识别信号，绝不点击） */
        val GAME_AD_REGEX = Regex("""点击进入游戏|进入游戏|点击试玩|立即试玩|免费试玩|开始试玩|立即下载试玩|点击游玩|点击玩游戏|点击开玩|点击去玩|立即体验游戏""")

        /** 商城/个人页/剧场/搜索页等非刷剧页的排除特征：命中后不触发自动跳过，避免干扰正常浏览 */
        private val EXCLUDED_NAV_TABS = setOf("商城", "剧场", "我的")
        private val EXCLUDED_TOP_TABS = setOf("综合", "剧集", "视频", "讨论", "小说", "筛选", "找剧", "热播榜", "飙升榜", "新剧榜", "预约榜")
        private val EXCLUDED_PAGE_REGEX = Regex("""^(?:购物车|我的订单|全部订单|待付款|待发货|待收货|待评价|收货地址|搜索商品|领券中心|我的收藏|浏览历史|历史记录|猜你想搜|搜索历史|热门搜索|我的预约|清屏|同系列剧[·•]?预告|新剧预告|剧集预告|\d+(?:\.\d+)?万?人预约)$""")

        /** 推荐流信息流广告特征：顶部合规栏、广告创意免责字样、以及明确属于广告的下载/福利/跳转按钮（命中即跳） */
        val FEED_AD_REGEX = Regex(
            """版本号[:：]?.{0,24}权限.{0,12}隐私|本素材为广告|广告创意|^(?:立即下载|官方下载|免费下载|点击下载|高速下载|安全下载|下载游戏|立即安装|免费获取|跳转微信|跳转淘宝|跳转京东|跳转拼多多|跳转第三方|\d+秒下载|商家推荐|精彩应用|领取福利|领福利|了解更多|立即体验|立即咨询|打开应用|打开[Aa]pp)[>›》]?$"""
        )

        /** 信息流通用转化按钮（只要不在商城/剧场/个人页且非正片，命中即跳，不设播放器或坐标限制） */
        private val FEED_CTA_REGEX = Regex("""^(?:查看详情|立即领取|立即前往|立即购买|立即抢购|免费领取|去看看|去领取|去体验|去下载)[>›》]?$""")

        /**
         * 商城推广卡片广告的特征文字（「商城好物省心选」）。
         * 不用整串 contains：广告 SDK 会在文字间插隐形字符（零宽空格等指纹），
         * 肉眼与日志里看起来一模一样却匹配不上；这里允许字间夹杂任意空白，
         * 配合 normalizeText 丢弃零宽字符后可稳定命中。
         */
        val MALL_PROMO_REGEX = Regex("""商\s*城\s*好\s*物\s*省\s*心\s*选""")

        private const val AD_LABEL = "广告"

        private const val POLL_INTERVAL_MS = 350L
        private const val FAST_POLL_INTERVAL_MS = 45L
        private const val MIN_SCAN_GAP_MS = 100L
        private const val FAST_MIN_SCAN_GAP_MS = 12L
        private const val WINDOW_NODE_LIMIT = 1000

        const val MAX_LOG_ENTRIES = 100

        // ---- 供 UI 订阅的状态 ----
        val running = MutableStateFlow(false)
        val state = MutableStateFlow(State.IDLE)
        val countdownRemain = MutableStateFlow(-1)
        val skipCount = MutableStateFlow(0)
        val todaySkipCount = MutableStateFlow(0)
        val logs = MutableStateFlow<List<String>>(emptyList())

        @Volatile
        private var logContext: Context? = null

        @Volatile
        private var instance: AdSkipService? = null

        /** 一键关闭无障碍服务（Android 7.0+ 原生支持，无需进入系统设置） */
        fun requestDisableSelf(): Boolean {
            val svc = instance ?: return false
            svc.mainHandler.post {
                svc.appendLog("已一键关闭无障碍服务")
                svc.disableSelf()
            }
            return true
        }

        /** 实时更新反馈悬浮球整体透明度 */
        fun updateFeedbackAlpha(ctx: Context) {
            instance?.feedbackOverlay?.restoreAlpha(ctx)
        }

        /** 从主界面手动触发一次上滑，用于验证手势在当前设备上是否有效 */
        fun requestTestSwipe(): Boolean {
            val svc = instance ?: return false
            svc.mainHandler.post { svc.swipeUp("手动测试") }
            return true
        }

        /**
         * 从主界面一键触发「截图 + 问题反馈」：与红果内悬浮反馈点是同一流程，
         * 供用户在 App 界面里随时提交问题（截图为触发瞬间的当前屏幕）。
         */
        fun requestFeedback(): Boolean {
            val svc = instance ?: return false
            return svc.onFeedbackTapped(FeedbackSource.IN_APP)
        }

        const val EXTRA_REPORT_ID = "feedbackId"

        /** A stale dialog must never submit or cancel a more recent screenshot. */
        fun submitPendingFeedback(
            host: android.app.Activity,
            id: Long,
            note: String,
            channel: FeedbackChannel = FeedbackChannel.SHARE
        ): Boolean {
            val svc = instance ?: return false
            if (svc.pending?.id != id) return false
            svc.submitPendingInternal(host, note, channel)
            return true
        }

        fun discardPendingFeedback(id: Long) {
            val svc = instance ?: return
            if (svc.pending?.id == id) {
                svc.clearPending()
                svc.appendLog("已取消本次反馈")
            }
        }

        fun hasPendingFeedback(id: Long): Boolean = instance?.pending?.id == id

        fun loadSavedLogs(ctx: Context) {
            logContext = ctx.applicationContext
            if (logs.value.isEmpty()) {
                val saved = Prefs.getSavedLogs(ctx)
                if (saved.isNotEmpty()) logs.value = saved
            }
        }

        fun clearLogs(ctx: Context? = null) {
            val target = ctx?.applicationContext ?: logContext
            logs.value = emptyList()
            if (target != null) Prefs.saveLogs(target, emptyList())
        }

        /** 供界面层写入运行日志（如截图授权结果），会一并出现在反馈报告中 */
        fun appendLogExternal(msg: String) {
            val line = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date()) + "  " + msg
            val updated = (logs.value + line).takeLast(MAX_LOG_ENTRIES)
            logs.value = updated
            logContext?.let { Prefs.saveLogs(it, updated) }
        }
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val tsFormat = SimpleDateFormat("HH:mm:ss.SSS", Locale.getDefault())

    private val planner = SkipPlanner()
    private var lastSheetLikely = false
    private var activeFrame: Rect? = null
    private var lastScan: ScanResult? = null          // 最近一轮扫描结果（反馈用）
    private var lastForegroundPackage: String? = null // 最近一次前台包名（反馈用）
    private val feedbackOverlay = FeedbackOverlay()
    private data class PendingFeedback(
        val id: Long,
        val shot: Bitmap?,
        val scan: ScanResult?,
        val texts: List<String>,
        val foregroundPkg: String?,
        val serviceState: State
    )

    private var capturing: Long? = null
    private var lastReportAt = -8000L
    private var pending: PendingFeedback? = null
    private val expireFeedback = Runnable {
        clearPending()
        appendLog("反馈描述长时间未提交，本次反馈已自动放弃")
    }
    private var scheduledAt = Long.MAX_VALUE
    private var lastScanAt = -MIN_SCAN_GAP_MS
    @Volatile
    private var updateChecking = false

    // Content changes, retries and the periodic poll share one pending scan. A stream of
    // accessibility events must neither starve the deadline nor enqueue hundreds of scans.
    private val ticker = Runnable {
        scheduledAt = Long.MAX_VALUE
        lastScanAt = SystemClock.elapsedRealtime()
        val active = try {
            scanOnce()
        } catch (e: Exception) {
            appendLog("扫描出错: ${e.message}")
            false
        }
        // 仅在亮屏且红果处于前台时保持高频轮询；切出红果或息屏后彻底休眠（0 唤醒、0 耗电），
        // 防止国产 ROM 省电卫士因后台高频唤醒强制关闭无障碍服务。
        if (active) {
            val poll = if (Prefs.isFastSkipEnabled(this)) FAST_POLL_INTERVAL_MS else POLL_INTERVAL_MS
            scheduleScan(poll)
        }
    }

    private fun scheduleScan(delayMs: Long) {
        val now = SystemClock.elapsedRealtime()
        val minGap = if (Prefs.isFastSkipEnabled(this)) FAST_MIN_SCAN_GAP_MS else MIN_SCAN_GAP_MS
        val at = maxOf(now + delayMs, lastScanAt + minGap)
        if (at >= scheduledAt) return
        mainHandler.removeCallbacks(ticker)
        scheduledAt = at
        mainHandler.postDelayed(ticker, at - now)
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        loadSavedLogs(this)
        running.value = true
        KeepAliveService.sync(this)
        if (Prefs.isAdBlockEnabled(this) && !AdBlockState.running.value &&
            runCatching { android.net.VpnService.prepare(this) == null }.getOrDefault(false)
        ) {
            AdBlockVpnService.start(this)
        }
        skipCount.value = Prefs.getSkipCount(this)
        todaySkipCount.value = Prefs.getTodaySkipCount(this)
        // 监测列表固定为两款红果官方应用（短剧 + 免费漫剧）：清理历史遗留（曾因"自动学习"
        // 误加其他应用，导致"打开红果短剧"提示未安装、并误监测无关应用）；
        // 老版本升级后这一步会自动把「红果免费漫剧」补进监测列表
        if (Prefs.getTargetPackages(this) != Prefs.DEFAULT_TARGETS) {
            Prefs.setTargetPackages(this, Prefs.DEFAULT_TARGETS)
            appendLog("已重置监测列表为：某果短剧 + 某果免费漫剧")
        }
        val dm = resources.displayMetrics
        val orient = if (dm.heightPixels >= dm.widthPixels) "竖屏" else "横屏"
        appendLog("服务已启动 v${BuildConfig.VERSION_NAME}（屏幕 ${dm.widthPixels}×${dm.heightPixels}，$orient）")
        mainHandler.removeCallbacks(ticker)
        scheduledAt = Long.MAX_VALUE
        scheduleScan(0L)
    }

    override fun onDestroy() {
        if (instance === this) {
            instance = null
            running.value = false
            KeepAliveService.sync(this)
            publishState(State.IDLE, -1)
        }
        mainHandler.removeCallbacksAndMessages(null)
        capturing = null
        clearPending()
        feedbackOverlay.release()
        super.onDestroy()
    }

    override fun onInterrupt() {}

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        when (event?.eventType) {
            AccessibilityEvent.TYPE_TOUCH_INTERACTION_START ->
                planner.touch(SystemClock.elapsedRealtime(), Prefs.isFastSkipEnabled(this))
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> scheduleScan(0L)
            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED, AccessibilityEvent.TYPE_VIEW_SCROLLED ->
                if (event.packageName?.toString() in Prefs.DEFAULT_TARGETS) {
                    scheduleScan(if (Prefs.isFastSkipEnabled(this)) 0L else 35L)
                }
            else -> Unit
        }
    }

    // ------------------------------------------------------------------ 扫描

    /** 返回 true 表示红果正在亮屏前台监测（需维持轮询）；返回 false 表示空闲/切出/息屏（立即休眠）。 */
    private fun scanOnce(): Boolean {
        val screenOn = getSystemService(android.os.PowerManager::class.java)?.isInteractive ?: true
        if (!screenOn) {
            feedbackOverlay.setVisible(this, false)
            planner.reset()
            activeFrame = null
            publishState(State.IDLE, -1)
            return false
        }
        val root = rootInActiveWindow
        val pkg = root?.packageName?.toString()
        val targets = Prefs.getTargetPackages(this)
        val inTarget = pkg != null && pkg in targets
        if (lastForegroundPackage != pkg) {
            planner.reset()
            lastScan = null
        }
        lastForegroundPackage = pkg
        feedbackOverlay.setVisible(this, inTarget)
        if (!inTarget || !Prefs.isDisclaimerAccepted(this) || !Prefs.isAutoSwipeEnabled(this)) {
            // 切换应用、未同意免责声明或暂停时立即丢弃之前累计的确认时间，并停止后台轮询。
            planner.reset()
            activeFrame = null
            publishState(State.IDLE, -1)
            return false
        }

        val found = scanAllWindows(root, pkg)
        maybeCheckUpdateInBackground()
        // A scan can span multiple accessibility events. Never apply stale gestures to another app.
        val current = rootInActiveWindow
        if (current?.packageName?.toString() != pkg || current?.windowId != root.windowId) {
            planner.reset()
            return false
        }
        handleInTarget(found, SystemClock.elapsedRealtime())
        return true
    }

    private fun maybeCheckUpdateInBackground() {
        if (updateChecking) return
        val reminders = UpdateReminders(this)
        val now = System.currentTimeMillis()
        if (!reminders.isAutoPromptEnabled() || !reminders.backgroundDue(now)) return
        updateChecking = true
        Thread {
            try {
                val release = kotlinx.coroutines.runBlocking { GitHubReleases.latest() }
                val checkedAt = System.currentTimeMillis()
                reminders.checked(checkedAt)
                if (release != null &&
                    GitHubReleases.isNewer(release.version, BuildConfig.VERSION_NAME) &&
                    reminders.shouldNotify(release.version, checkedAt)
                ) {
                    UpdateNotifier.notifyAvailable(this, release)
                    reminders.notified(release.version, checkedAt)
                }
            } catch (_: Exception) {
            } finally {
                updateChecking = false
            }
        }.start()
    }

    private fun scanAllWindows(activeRoot: AccessibilityNodeInfo, pkg: String): ScanResult {
        val display = displayFrame()
        val frame = windowFrame(activeRoot, display)
        activeFrame = frame
        val merged = findAdSignature(activeRoot, WINDOW_NODE_LIMIT, frame)
        // Keep the active root even if Android only returns overlay windows in this snapshot.
        val others = runCatching { windows }.getOrNull().orEmpty()
        for (window in others) {
            if (window.id == activeRoot.windowId) continue
            val other = runCatching { window.root }.getOrNull() ?: continue
            if (other.packageName?.toString() != pkg) continue
            merged.mergeFrom(findAdSignature(other, WINDOW_NODE_LIMIT, windowFrame(other, display)))
        }
        return merged
    }

    @Suppress("DEPRECATION")
    private fun displayFrame(): Rect {
        val size = android.graphics.Point()
        getSystemService(android.view.WindowManager::class.java)?.defaultDisplay?.getRealSize(size)
        val dm = resources.displayMetrics
        return Rect(0, 0, size.x.takeIf { it > 0 } ?: dm.widthPixels, size.y.takeIf { it > 0 } ?: dm.heightPixels)
    }

    internal fun windowFrame(root: AccessibilityNodeInfo, display: Rect): Rect {
        val frame = Rect()
        root.getBoundsInScreen(frame)
        // Some full-screen player roots are offset by almost an entire screen during paging.
        // Their visible children still use absolute display coordinates.
        if (frame.isEmpty || !display.contains(frame.centerX(), frame.centerY())) return Rect(display)
        return if (frame.intersect(display)) frame else Rect(display)
    }

    internal class ScanResult {
        var countdownSec: Int = -1
        var countdownText: String? = null   // 触发倒计时识别的原始文字（诊断用）
        var countdownUnknown: Boolean = false // 只匹配到倒计时尾部文案（数字拆到别的节点且未配对到）：锁定但剩余秒数未知
        var adChip: Boolean = false
        var adChipText: String? = null      // 触发角标识别的原始文字（诊断用）
        var unlocked: Boolean = false
        var unlockText: String? = null      // 「上滑继续观看」类提示原文（诊断用）
        var promoAd: Boolean = false
        var promoAdText: String? = null     // 推广类广告特征原文（直播中/讲解中/点击进入游戏等）
        var sheet: Boolean = false          // 底部商品面板特征（查看详情等，决定上滑起手位置）
        var lockedToast: Boolean = false    // 红果提示「倒计时结束后即可滑动」（锁定期信号）
        var textNodeCount: Int = 0          // 屏幕内可读文字节点数（0=画面型广告特征）
        var mallPromoAd: Boolean = false    // 商城推广卡片广告特征（可读文字极少，含"商城好物省心选"）
        var skipNode: AccessibilityNodeInfo? = null
        var visualKind: AdLayout.Kind? = null
        var program = false
        var skipBounds: Rect? = null
        var chipTimer = false

        fun mergeFrom(f: ScanResult) {
            countdownUnknown = countdownUnknown || f.countdownUnknown
            if (f.countdownSec >= 0 && (countdownSec < 0 || (chipTimer && !f.chipTimer) ||
                    (chipTimer == f.chipTimer && f.countdownSec > countdownSec))) {
                chipTimer = f.chipTimer
                countdownSec = f.countdownSec
                countdownText = f.countdownText
            }
            if (!adChip && f.adChip) {
                adChip = true
                adChipText = f.adChipText
            }
            if (!unlocked && f.unlocked) {
                unlocked = true
                unlockText = f.unlockText
            }
            if (!promoAd && f.promoAd) {
                promoAd = true
                promoAdText = f.promoAdText
            }
            if (!sheet && f.sheet) sheet = true
            if (!lockedToast && f.lockedToast) lockedToast = true
            if (!mallPromoAd && f.mallPromoAd) mallPromoAd = true
            textNodeCount += f.textNodeCount
            if (skipNode == null && skipBounds == null) {
                skipNode = f.skipNode
                skipBounds = f.skipBounds
            }
            if (visualKind == null || f.visualKind == AdLayout.Kind.WIDE_WAIT) visualKind = f.visualKind
            program = program || f.program
        }
    }

    internal fun findAdSignature(root: AccessibilityNodeInfo, nodeLimit: Int, frame: Rect): ScanResult {
        val layout = AdLayout(frame)
        val bounds = Rect()
        val result = ScanResult()
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var visited = 0
        // 拆分布局配对用：倒计时剩余秒数节点 + 尾部文案节点（见下方组装逻辑）
        val numberCandidates = ArrayList<Pair<Int, Rect>>()
        var tailBounds: Rect? = null
        // 推荐流顶部应用合规栏（版本号 / 权限 / 隐私 / 备案常拆分为多个独立可点 TextView）
        var topVersionNode = false
        var topPolicyNode = false
        var feedCtaText: String? = null
        var excludedPage = false
        var excludedTopTabs = 0
        while (queue.isNotEmpty() && visited < nodeLimit) {
            val node = queue.removeFirst()
            visited++
            // 归一化特殊空白和全角字符，避免界面排版差异影响匹配。
            val text = normalizeText(node.text?.toString())
            val desc = normalizeText(node.contentDescription?.toString())

            node.getBoundsInScreen(bounds)
            val visible = node.isVisibleToUser && !bounds.isEmpty && frame.contains(bounds.centerX(), bounds.centerY())
            val id = node.viewIdResourceName?.substringAfterLast('/')
            layout.observe(node.className?.toString(), id, bounds, visible, node.childCount == 0, text, desc)
            if (visible && result.skipNode == null && result.skipBounds == null && node.isEnabled &&
                (id in SKIP_BUTTON_IDS || isSkipText(text) || isSkipText(desc)) &&
                !isWaitingToSkip(text) && !isWaitingToSkip(desc)
            ) {
                val compact = bounds.width() <= frame.width() * .45f && bounds.height() <= frame.height() * .20f
                val corner = bounds.centerY() < frame.top + frame.height() * .30f ||
                    bounds.centerY() > frame.bottom - frame.height() * .30f
                val skip = node.findClickableSelfOrParent(frame)
                // A numeric label without a clickable button may still be counting down.
                if (compact && (skip != null || id in SKIP_BUTTON_IDS ||
                        (corner && listOfNotNull(text, desc).none { value -> value.any { it.isDigit() } }))) {
                    result.skipNode = skip
                    if (corner || id in SKIP_BUTTON_IDS) result.skipBounds = Rect(bounds)
                }
            }
            if (!excludedPage && visible &&
                node.className?.toString()?.endsWith("EditText") == true &&
                bounds.top <= frame.top + frame.height() * 0.22f
            ) {
                excludedPage = true
            }
            if (!visible || (text == null && desc == null)) {
                collectChildren(node, queue)
                continue
            }
            result.textNodeCount++
            if (!result.mallPromoAd) {
                val mallHit = { s: String? -> s != null && s.length <= 40 && MALL_PROMO_REGEX.containsMatchIn(s) }
                if (mallHit(text) || mallHit(desc)) result.mallPromoAd = true
            }
            for (value in listOfNotNull(text, desc)) {
                val sec = matchCountdown(value)
                if (sec >= 0) {
                    val chip = CHIP_COUNTDOWN_REGEX.matches(value)
                    if (chip && !isInAdChipCorner(node, frame)) continue
                    if (result.countdownSec < 0 || (result.chipTimer && !chip) ||
                        (result.chipTimer == chip && sec > result.countdownSec)) {
                        result.countdownSec = sec
                        result.countdownText = value.take(24)
                        result.chipTimer = chip
                    }
                }
                if (numberCandidates.size < 16) {
                    val number = COUNTDOWN_NUMBER_REGEX.matchEntire(value)?.groupValues?.get(1)?.toIntOrNull()
                    if (number != null && number in 0..90) numberCandidates.add(number to Rect(bounds))
                }
                if (tailBounds == null && value.length <= 24 && COUNTDOWN_TAIL_REGEX.containsMatchIn(value)) {
                    tailBounds = Rect(bounds)
                }
            }
            if (!result.adChip && (isAdLabel(text) || isAdLabel(desc))) {
                // 识别右上角插播「广告」角标，以及推荐流左下角（底栏上方）的「广告」标签。
                if (isInAdChipCorner(node, frame) || isInBottomLeftAdBadge(node, frame)) {
                    result.adChip = true
                    result.adChipText = (text ?: desc)?.take(16)
                }
            }
            if (!result.adChip && isInBottomLeftAdBadge(node, frame) &&
                ((text != null && text.startsWith(AD_LABEL) && text.length <= 40) ||
                    (desc != null && desc.startsWith(AD_LABEL) && desc.length <= 40))
            ) {
                result.adChip = true
                result.adChipText = (text ?: desc)?.take(16)
            }
            if (!result.unlocked && (isUnlockHint(text) || isUnlockHint(desc))) {
                result.unlocked = true
                result.unlockText = (text ?: desc)?.take(16)
            }
            if (!result.promoAd && (isPromoAd(text) || isPromoAd(desc))) {
                result.promoAd = true
                result.promoAdText = (text ?: desc)?.take(16)
            }
            if (bounds.top <= frame.top + frame.height() * 0.34f) {
                for (value in listOfNotNull(text, desc)) {
                    if (value.startsWith("版本号")) topVersionNode = true
                    if (value == "权限" || value == "隐私" || value == "备案") topPolicyNode = true
                }
            }
            if (!excludedPage) {
                val label = text ?: desc
                if (label != null && label in EXCLUDED_NAV_TABS &&
                    bounds.top >= frame.top + frame.height() * 0.84f &&
                    (node.isSelected || node.parent?.isSelected == true)
                ) {
                    excludedPage = true
                } else if (bounds.top <= frame.top + frame.height() * 0.25f &&
                    (text == "搜索" || (label != null && label in EXCLUDED_TOP_TABS && ++excludedTopTabs >= 2))
                ) {
                    excludedPage = true
                } else if ((text != null && EXCLUDED_PAGE_REGEX.matches(text)) ||
                    (desc != null && EXCLUDED_PAGE_REGEX.matches(desc))
                ) {
                    excludedPage = true
                }
            }
            if (feedCtaText == null) {
                val cta = listOfNotNull(text, desc).firstOrNull { it.length <= 10 && FEED_CTA_REGEX.matches(it) }
                if (cta != null) feedCtaText = cta
            }
            if (!result.sheet && (text?.contains("查看详情") == true || desc?.contains("查看详情") == true)) {
                result.sheet = true
            }
            if (!result.lockedToast && (text?.contains(LOCKED_TOAST_REGEX) == true ||
                        desc?.contains(LOCKED_TOAST_REGEX) == true)
            ) {
                result.lockedToast = true
            }
            collectChildren(node, queue)
        }
        result.visualKind = layout.classify(result.textNodeCount, result.adChip)
        result.program = layout.program
        if (!result.promoAd && topVersionNode && topPolicyNode) {
            result.promoAd = true
            result.promoAdText = "顶部应用合规栏"
        }
        if (!result.promoAd && !result.program && !excludedPage && feedCtaText != null) {
            result.promoAd = true
            result.promoAdText = feedCtaText
        }
        if (excludedPage) {
            result.promoAd = false
            result.promoAdText = null
            result.adChip = false
            result.adChipText = null
            result.visualKind = null
        }
        if ((result.countdownSec < 0 || result.chipTimer) && tailBounds != null) {
            val tb = tailBounds
            result.chipTimer = false
            result.countdownSec = -1
            var bestVal = -1
            var bestDist = Int.MAX_VALUE
            for ((v, r) in numberCandidates) {
                // 同一行的相邻控件：纵向几乎对齐、横向距离有限
                val dy = kotlin.math.abs(r.centerY() - tb.centerY())
                val dx = kotlin.math.abs(r.centerX() - tb.centerX())
                if (dy <= maxOf(tb.height(), r.height()) && dx <= frame.width() * .52f && dx + dy < bestDist) {
                    bestDist = dx + dy
                    bestVal = v
                }
            }
            if (bestVal >= 0) {
                result.countdownSec = bestVal
                result.countdownText = "组装:$bestVal"
            } else {
                // 只读到尾部文案、配不到数字：仍然是在锁定期，但剩余秒数未知
                result.countdownUnknown = true
                result.countdownText = "尾部文案(秒数未知)"
            }
        }
        return result
    }

    private fun collectChildren(node: AccessibilityNodeInfo, queue: ArrayDeque<AccessibilityNodeInfo>) {
        for (i in 0 until node.childCount) {
            node.getChild(i)?.let { queue.add(it) }
        }
    }

    /** 节点中心点是否落在窗口可视范围内（屏幕外的翻页残留节点一律无视） */
    private fun isVisibleOnScreen(node: AccessibilityNodeInfo, frame: Rect): Boolean {
        val r = Rect()
        node.getBoundsInScreen(r)
        if (!node.isVisibleToUser || r.isEmpty) return false
        return frame.contains(r.centerX(), r.centerY())
    }

    /** 插播广告的「广告」角标（顶部 30% 的右上角或左上角区域） */
    private fun isInAdChipCorner(node: AccessibilityNodeInfo, frame: Rect): Boolean {
        if (frame.width() <= 0 || frame.height() <= 0) return true
        val r = Rect()
        node.getBoundsInScreen(r)
        if (r.isEmpty) return false
        return r.top <= frame.top + frame.height() * 0.30f &&
            (r.left >= frame.left + frame.width() * 0.50f || r.right <= frame.left + frame.width() * 0.35f)
    }

    /** 推荐流信息流广告的「广告」标签（左下区域，宽松适配不同屏幕比例） */
    private fun isInBottomLeftAdBadge(node: AccessibilityNodeInfo, frame: Rect): Boolean {
        if (frame.width() <= 0 || frame.height() <= 0) return false
        val r = Rect()
        node.getBoundsInScreen(r)
        if (r.isEmpty) return false
        return r.left <= frame.left + frame.width() * 0.42f &&
            r.top >= frame.top + frame.height() * 0.60f &&
            r.bottom <= frame.bottom - frame.height() * 0.04f
    }

    // ------------------------------------------------------------------ 广告决策

    internal fun handleInTarget(found: ScanResult, now: Long) {
        val previous = lastScan
        lastScan = found
        val fast = Prefs.isFastSkipEnabled(this)
        val step = planner.next(found, now, Prefs.isVisualAdFallbackEnabled(this),
            Prefs.getFallbackWaitMs(this), Prefs.getExtraDelayMs(this), fast)
        if (found.visualKind != null && found.visualKind != previous?.visualKind) {
            appendLog("识别到" + found.visualKind!!.label)
        }
        if (step.state == State.AD_COUNTDOWN && state.value != step.state) {
            appendLog("等待广告倒计时，剩余 " + step.remaining + " 秒")
        }
        publishState(step.state, step.remaining)
        scheduleScan(step.scanIn)
        val action = step.action ?: return
        val reason = step.reason + "，第 " + planner.attempts + " 次"
        val accepted = when (action) {
            SkipPlanner.Action.CLICK -> clickSkip(found, reason)
            SkipPlanner.Action.SWIPE -> {
                lastSheetLikely = found.sheet || found.promoAd || found.mallPromoAd ||
                    found.visualKind == AdLayout.Kind.LIVE || found.visualKind == AdLayout.Kind.PLAYABLE ||
                    found.visualKind == AdLayout.Kind.FEED_PLAYABLE || found.visualKind == AdLayout.Kind.EMBEDDED
                swipeUp(reason)
            }
        }
        if (accepted) {
            skipCount.value += 1
            Prefs.setSkipCount(this, skipCount.value)
            todaySkipCount.value = Prefs.incrementTodaySkipCount(this)
        } else {
            planner.rejected(now, fast)
            appendLog("动作未被系统接受，将复查当前页面")
        }
    }

    private fun clickSkip(found: ScanResult, reason: String): Boolean {
        if (runCatching { found.skipNode?.performAction(AccessibilityNodeInfo.ACTION_CLICK) }.getOrNull() == true) {
            appendLog("$reason，已点击跳过")
            return true
        }
        // A non-clickable SDK skip control can still receive a touch. Never tap the ad body.
        val box = found.skipBounds ?: return false
        val tap = Path().apply { moveTo(box.exactCenterX(), box.exactCenterY()) }
        val duration = if (Prefs.isFastSkipEnabled(this)) 15L else 55L
        return sendGesture(tap, duration, "$reason，点按按钮")
    }

    private fun swipeUp(reason: String): Boolean {
        val frame = activeFrame ?: displayFrame()
        if (frame.isEmpty) return false
        // 实测日志验证：游戏/试玩卡片沿左侧边缘长距离上滑（x=12%, y=74%→22%）首次成功率最高；
        // 重试时再轮换右侧边缘与中部轨道，避免被游戏画布吃掉触摸。
        val attempt = planner.attempts
        val xRatio = when {
            attempt <= 1 -> if (lastSheetLikely) .12f else .50f
            attempt % 3 == 2 -> .86f
            attempt % 3 == 0 -> .16f
            else -> .38f
        }
        val upper = attempt > 1 && attempt % 2 == 0
        val x = frame.left + frame.width() * xRatio
        val y = frame.top + frame.height() * if (upper) .58f else .74f
        val end = frame.top + frame.height() * if (upper) .12f else .22f
        val path = Path().apply {
            moveTo(x, y)
            lineTo(x, end)
        }
        val duration = if (Prefs.isFastSkipEnabled(this)) 100L else 190L
        return sendGesture(path, duration, "$reason，上滑")
    }

    private fun sendGesture(path: Path, duration: Long, label: String): Boolean {
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, duration))
            .build()
        return dispatchGesture(gesture, object : GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) {
                appendLog("$label，手势已完成")
            }

            override fun onCancelled(gestureDescription: GestureDescription?) {
                appendLog("$label，手势被系统取消")
                if (instance === this@AdSkipService) {
                    planner.rejected(SystemClock.elapsedRealtime())
                    scheduleScan(400L)
                }
            }
        }, mainHandler)
    }

    // ------------------------------------------------------------------ 一键反馈

    /** 反馈触发来源，用于报告正文。 */
    enum class FeedbackSource { OVERLAY, IN_APP }

    private var feedbackSource = FeedbackSource.OVERLAY

    /** 悬浮按钮轻点回调：抓取当前页面截图 → 弹出描述输入页 → 合并提交 */
    fun onFeedbackTapped(source: FeedbackSource = FeedbackSource.OVERLAY): Boolean {
        val now = SystemClock.elapsedRealtime()
        // 冷却 8 秒 + 进行中保护（截图抓取中/等描述中都不允许再触发）：防误触反复弹窗
        if (capturing != null || pending != null || now - lastReportAt < 8000L) return false
        lastReportAt = now
        capturing = now
        feedbackSource = source
        mainHandler.post { captureReport(now) }
        return true
    }

    private fun captureReport(id: Long) {
        feedbackOverlay.setAlpha(0f)
        appendLog("收到一键反馈，正在抓取当前页面…")
        // 兜底：截图回调迟迟不返回则放弃本次（晚到的回调会被 onShotReady 忽略）
        mainHandler.postDelayed({
            if (capturing == id) {
                capturing = null
                feedbackOverlay.restoreAlpha(this)
                appendLog("反馈抓取超时，已取消")
            }
        }, 6000L)
        mainHandler.postDelayed({
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                try {
                    takeScreenshot(
                        Display.DEFAULT_DISPLAY,
                        ContextCompat.getMainExecutor(this),
                        object : AccessibilityService.TakeScreenshotCallback {
                            override fun onSuccess(screenshot: AccessibilityService.ScreenshotResult) {
                                var soft: Bitmap? = null
                                try {
                                    soft = Bitmap.wrapHardwareBuffer(
                                        screenshot.hardwareBuffer,
                                        screenshot.colorSpace
                                    )?.copy(Bitmap.Config.ARGB_8888, false)
                                } catch (_: Exception) {
                                } finally {
                                    try {
                                        screenshot.hardwareBuffer.close()
                                    } catch (_: Exception) {
                                    }
                                }
                                onShotReady(id, soft)
                            }

                            override fun onFailure(errorCode: Int) {
                                appendLog("截图失败（错误码 $errorCode），可填写文字描述反馈")
                                onShotReady(id, null)
                            }
                        }
                    )
                } catch (e: Exception) {
                    appendLog("截图异常：${e.message}")
                    onShotReady(id, null)
                }
            } else {
                // Android 11 以下：用 MediaProjection 常驻捕捉取最新一帧
                //（需用户在设置页授权一次，之后全程静默）
                Thread {
                    val bmp = ScreenCapture.captureLatest()
                    mainHandler.post {
                        if (bmp == null) {
                            appendLog(
                                if (!ScreenCapture.isReady)
                                    "屏幕截图未授权：请在 App 设置里点「开启屏幕截图」（本次反馈不带截图）"
                                else
                                    "屏幕截图已授权但取帧失败：${ScreenCapture.lastError ?: "未知原因"}（本次反馈不带截图）"
                            )
                        }
                        onShotReady(id, bmp)
                    }
                }.start()
            }
        }, 200L)
    }

    /**
     * 截图结果就绪（null=未授权/取帧失败，仍允许纯文字反馈）：
     * 先固化识别快照与屏幕文字，再弹出描述输入页。
     * 必须在弹框前缓存——用户打字期间红果已转后台，提交时再读节点树会拿不到目标 App 的窗口。
     */
    private fun onShotReady(id: Long, bmp: Bitmap?) {
        if (capturing != id) {
            bmp?.recycle()
            return
        }
        capturing = null
        pending = PendingFeedback(id, bmp, lastScan, dumpVisibleTexts(40), lastForegroundPackage, state.value)
        feedbackOverlay.restoreAlpha(this)
        mainHandler.postDelayed(expireFeedback, 5 * 60 * 1000L)
        try {
            startActivity(
                Intent(this, FeedbackInputActivity::class.java)
                    .putExtra(EXTRA_REPORT_ID, id)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        } catch (e: Exception) {
            clearPending()
            appendLog("无法打开描述输入页，已取消反馈")
            Toast.makeText(this, R.string.feedback_cancelled, Toast.LENGTH_LONG).show()
        }
    }

    /** 合并用户描述，按选择渠道提交到 GitHub Issue 或本地分享。 */
    private fun submitPendingInternal(host: android.app.Activity, note: String, channel: FeedbackChannel) {
        val report = pending ?: return
        clearPending()
        appendLog("已确认生成反馈")
        finishReport(host, report, note.trim(), channel)
    }

    private fun clearPending() {
        mainHandler.removeCallbacks(expireFeedback)
        pending = null
    }

    private fun finishReport(
        host: android.app.Activity,
        report: PendingFeedback,
        note: String,
        channel: FeedbackChannel
    ) {
        val bmp = report.shot
        try {
            val ts = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault()).format(Date())
            val dir = File(cacheDir, "feedback").apply { mkdirs() }
            val reportText = buildReportText(note, report)
            val txtFile = File(dir, "feedback_$ts.txt")
            txtFile.writeText(reportText)
            var imgFile: File? = null
            if (bmp != null) {
                val f = File(dir, "feedback_$ts.png")
                try {
                    FileOutputStream(f).use { bmp.compress(Bitmap.CompressFormat.PNG, 92, it) }
                    imgFile = f
                } catch (_: Exception) {
                }
            }
            appendLog("反馈已生成：${txtFile.name}${if (imgFile != null) "（含截图）" else "（无截图）"}")
            when (channel) {
                FeedbackChannel.EMAIL -> sendEmailFeedback(host, note, reportText, imgFile)
                FeedbackChannel.GITHUB_ISSUE -> openGitHubIssue(host, note, reportText)
                FeedbackChannel.SHARE -> shareReport(host, reportText, imgFile)
            }
        } catch (e: Exception) {
            appendLog("反馈生成失败：${e.message}")
            Toast.makeText(host, R.string.feedback_error, Toast.LENGTH_LONG).show()
        }
    }

    private fun sendEmailFeedback(host: android.app.Activity, note: String, reportText: String, screenshot: File?) {
        runCatching {
            val cm = host.getSystemService(android.content.ClipboardManager::class.java)
            cm?.setPrimaryClip(ClipData.newPlainText("feedback", reportText))
        }
        val subject = "[轻跃反馈] ${note.ifBlank { "广告跳过问题" }.take(36)} (v${BuildConfig.VERSION_NAME})"
        val mailIntent = if (screenshot != null && screenshot.isFile) {
            val imgUri = FileProvider.getUriForFile(host, "$packageName.fileprovider", screenshot)
            Intent(Intent.ACTION_SEND).apply {
                selector = Intent(Intent.ACTION_SENDTO, android.net.Uri.parse("mailto:"))
                putExtra(Intent.EXTRA_EMAIL, arrayOf(GitHubReleases.FEEDBACK_EMAIL))
                putExtra(Intent.EXTRA_SUBJECT, subject)
                putExtra(Intent.EXTRA_TEXT, reportText)
                putExtra(Intent.EXTRA_STREAM, imgUri)
                clipData = ClipData.newUri(host.contentResolver, "feedback_screenshot", imgUri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        } else {
            Intent(Intent.ACTION_SENDTO, android.net.Uri.parse("mailto:${GitHubReleases.FEEDBACK_EMAIL}")).apply {
                putExtra(Intent.EXTRA_EMAIL, arrayOf(GitHubReleases.FEEDBACK_EMAIL))
                putExtra(Intent.EXTRA_SUBJECT, subject)
                putExtra(Intent.EXTRA_TEXT, reportText)
            }
        }
        try {
            host.startActivity(mailIntent)
        } catch (_: Exception) {
            Toast.makeText(host, R.string.feedback_no_email_app, Toast.LENGTH_LONG).show()
        }
    }

    private fun openGitHubIssue(host: android.app.Activity, note: String, reportText: String) {
        runCatching {
            val cm = host.getSystemService(android.content.ClipboardManager::class.java)
            cm?.setPrimaryClip(ClipData.newPlainText("feedback", reportText))
        }
        val title = "[反馈] ${note.ifBlank { "广告跳过问题" }.take(40)} (v${BuildConfig.VERSION_NAME})"
        val compactBody = reportText.take(1400) +
            "\n\n（完整诊断报告已自动复制到剪贴板，如被截断可直接粘贴补充；如有截图也可直接拖入上传）"
        val uri = android.net.Uri.parse(GitHubReleases.ISSUES_URL).buildUpon()
            .appendQueryParameter("title", title)
            .appendQueryParameter("body", compactBody)
            .build()
        try {
            Toast.makeText(host, R.string.feedback_github_opened, Toast.LENGTH_LONG).show()
            host.startActivity(Intent(Intent.ACTION_VIEW, uri))
        } catch (e: Exception) {
            appendLog("打开 GitHub 反馈页失败：${e.message}")
            Toast.makeText(host, R.string.update_no_browser, Toast.LENGTH_LONG).show()
        }
    }

    private fun shareReport(host: android.app.Activity, reportText: String, screenshot: File?) {
        // 先将完整诊断文字复制到剪贴板：微信/QQ 等应用接收图片时会忽略附带文字，复制后可直接粘贴。
        runCatching {
            val cm = host.getSystemService(android.content.ClipboardManager::class.java)
            cm?.setPrimaryClip(ClipData.newPlainText("feedback", reportText))
        }
        val send = Intent(Intent.ACTION_SEND).apply {
            if (screenshot != null && screenshot.isFile) {
                val imgUri = FileProvider.getUriForFile(host, "$packageName.fileprovider", screenshot)
                type = "image/png"
                putExtra(Intent.EXTRA_STREAM, imgUri)
                putExtra(Intent.EXTRA_TEXT, reportText)
                clipData = ClipData.newUri(host.contentResolver, "feedback_screenshot", imgUri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } else {
                type = "text/plain"
                putExtra(Intent.EXTRA_SUBJECT, getString(R.string.share_feedback))
                putExtra(Intent.EXTRA_TEXT, reportText)
            }
        }
        val chooser = Intent.createChooser(send, getString(R.string.share_feedback)).apply {
            if (send.clipData != null) {
                clipData = send.clipData
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        }
        try {
            if (screenshot != null && screenshot.isFile) {
                Toast.makeText(host, R.string.feedback_copied_with_image, Toast.LENGTH_LONG).show()
            }
            host.startActivity(chooser)
        } catch (e: Exception) {
            appendLog("打开分享面板失败：${e.message}")
            Toast.makeText(host, R.string.share_failed, Toast.LENGTH_LONG).show()
        }
    }

    /**
     * 生成反馈文本：用户描述 + 设备信息 + 识别快照 + 屏幕可见文字 + 最近日志。
     */
    private fun buildReportText(note: String, report: PendingFeedback): String {
        val scanSnapshot = report.scan
        val screenTexts = report.texts
        val sb = StringBuilder()
        sb.appendLine("== 轻跃 · 问题反馈 ==")
        sb.appendLine("用户描述: ${if (note.isEmpty()) "（未填写）" else note}")
        sb.appendLine("来源: " + if (feedbackSource == FeedbackSource.IN_APP) "应用内按钮" else "某果内悬浮按钮")
        sb.appendLine("时间: " + SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date()))
        sb.appendLine("版本: ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
        sb.appendLine("设备: ${Build.MANUFACTURER} ${Build.MODEL} / Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
        val dm = resources.displayMetrics
        sb.appendLine("屏幕: ${dm.widthPixels}x${dm.heightPixels} ${if (dm.heightPixels >= dm.widthPixels) "竖屏" else "横屏"}")
        sb.appendLine("前台应用: ${report.foregroundPkg ?: lastForegroundPackage ?: "?"}")
        sb.appendLine("监测列表: ${Prefs.getTargetPackages(this).joinToString("、")}")
        sb.appendLine("画面兜底: ${if (Prefs.isVisualAdFallbackEnabled(this)) "开启" else "关闭"}")
        sb.appendLine("当前模式: ${report.serviceState} ｜ 本波尝试次数: ${planner.attempts} ｜ 累计跳过: ${skipCount.value}")
        // 用弹框前缓存的快照：提交时红果多半已转后台，lastScan 可能已被清空/覆盖
        val s = scanSnapshot
        if (s != null) {
            sb.appendLine(
                "识别快照: 倒计时=${if (s.countdownSec >= 0) "${s.countdownSec}秒(${s.countdownText})" else "无"}" +
                        " ｜ 右上角角标=${if (s.adChip) "有(${s.adChipText})" else "无"}" +
                        " ｜ 解锁提示=${if (s.unlocked) "有(${s.unlockText})" else "无"}"
            )
            sb.appendLine(
                "          推广特征=${if (s.promoAd) "有(${s.promoAdText})" else "无"}" +
                        " ｜ 商品面板=${if (s.sheet) "有" else "无"}" +
                        " ｜ 锁定提示=${if (s.lockedToast) "有" else "无"}"
            )
            sb.appendLine(
                "          商城卡片=${if (s.mallPromoAd) "有" else "无"}" +
                        " ｜ 页面结构=${s.visualKind?.label ?: "无"} ｜ 剧集控件=${s.program} ｜ 可见文字节点=${s.textNodeCount}"
            )
        } else {
            sb.appendLine("识别快照: （尚未产生扫描数据）")
        }
        sb.appendLine("-- 屏幕可见文字（供分析识别特征）--")
        if (screenTexts.isEmpty()) sb.appendLine("（读不到任何文字节点）") else screenTexts.forEach { sb.appendLine(it) }
        sb.appendLine("-- 最近运行日志 --")
        logs.value.takeLast(60).reversed().forEach { sb.appendLine(it) }
        return sb.toString()
    }

    /** 抓取当前屏幕上所有可见的短文字（诊断广告界面到底有哪些文字可读） */
    private fun dumpVisibleTexts(limit: Int): List<String> {
        val out = LinkedHashSet<String>()
        try {
            val roots = ArrayList<AccessibilityNodeInfo>()
            try {
                for (win in windows) {
                    val r = win.root ?: continue
                    if (r.packageName?.toString() in Prefs.getTargetPackages(this)) roots.add(r)
                }
            } catch (_: Exception) {
            }
            if (roots.isEmpty()) {
                rootInActiveWindow?.takeIf { it.packageName?.toString() in Prefs.getTargetPackages(this) }
                    ?.let { roots.add(it) }
            }
            val classCounts = LinkedHashMap<String, Int>()
            for (r in roots) {
                val frame = windowFrame(r, displayFrame())
                val queue = ArrayDeque<AccessibilityNodeInfo>()
                queue.add(r)
                var visited = 0
                while (queue.isNotEmpty() && visited < 900 && out.size < limit) {
                    val n = queue.removeFirst()
                    visited++
                    if (isVisibleOnScreen(n, frame)) {
                        val cls = n.className?.toString()?.substringAfterLast('.')
                        if (cls != null) classCounts[cls] = (classCounts[cls] ?: 0) + 1
                        val t = n.text?.toString() ?: n.contentDescription?.toString()
                        if (!t.isNullOrBlank() && t.length <= 24) out.add(t)
                    }
                    for (i in 0 until n.childCount) {
                        n.getChild(i)?.let { queue.add(it) }
                    }
                }
            }
            if (out.isEmpty() && classCounts.isNotEmpty()) {
                val summary = classCounts.entries.take(8).joinToString(", ") { "${it.key}=${it.value}" }
                out.add("[无文字节点，可见控件: $summary]")
            }
        } catch (_: Exception) {
        }
        return out.toList()
    }

    // ------------------------------------------------------------------ 文字特征

    private fun matchCountdown(s: String): Int {
        COUNTDOWN_REGEX.find(s)?.let {
            val sec = it.groupValues[1].toIntOrNull() ?: -1
            if (sec in 0..600) return sec
        }
        CHIP_COUNTDOWN_REGEX.matchEntire(s)?.let {
            val sec = it.groupValues[1].toIntOrNull() ?: -1
            if (sec in 0..90) return sec
        }
        return -1
    }

    /**
     * 文案归一化：全角数字/字母、各类 Unicode 空格（含不换行空格 U+00A0）、繁体「後」
     * 统一成常规字符后再匹配；零宽字符（U+200B–200F、U+2060、U+FEFF）直接丢弃。
     * 广告 SDK 的排版常混用这些字符——零宽字符肉眼不可见、日志里打印出来也一样，
     * 但会让「商城好物省心选」这类 contains/正则整体失配，导致广告漏检。
     */
    private fun normalizeText(s: String?): String? {
        if (s.isNullOrEmpty()) return null
        if (s.all { (it.code in 0x4E00..0x9FFF && it != '後') || it.code in 33..126 }) return s
        val sb = StringBuilder(s.length)
        for (ch in s) {
            when {
                ch in '０'..'９' -> { sb.append('0' + (ch - '０')) }
                ch == 'ｓ' -> { sb.append('s') }
                ch == 'Ｓ' -> { sb.append('S') }
                ch == '後' -> { sb.append('后') }
                ch.code in 0x200B..0x200F || ch.code == 0x2060 || ch.code == 0xFEFF -> Unit
                ch == '\u00A0' || ch == '\u3000' || ch.code == 0x202F || ch.code == 0x205F ||
                        ch.code in 0x2000..0x200A -> Unit
                else -> if (!ch.isWhitespace()) sb.append(ch)
            }
        }
        return sb.toString().ifEmpty { null }
    }

    private fun isAdLabel(s: String?): Boolean {
        if (s == null) return false
        return s == AD_LABEL || CHIP_COUNTDOWN_REGEX.matches(s) ||
            s == "广告·反馈" || s == "广告|反馈" || s == "广告｜反馈" || s == "赞助" || s == "推广"
    }

    private fun isSkipText(s: String?): Boolean =
        s != null && s.length <= 12 && SKIP_BUTTON.matches(s)

    private fun isWaitingToSkip(s: String?): Boolean =
        s != null && (s.contains("后") || s.contains("倒计时") || s.contains("片头") || s.contains("片尾"))

    private fun isUnlockHint(s: String?): Boolean {
        if (s == null || s.length > 26) return false
        return UNLOCK_HINT_REGEX.containsMatchIn(s)
    }

    private fun isPromoAd(s: String?): Boolean {
        if (s == null || s.length > 80) return false
        return LIVE_AD_REGEX.containsMatchIn(s) || GAME_AD_REGEX.containsMatchIn(s) ||
            FEED_AD_REGEX.containsMatchIn(s)
    }

    private fun AccessibilityNodeInfo.findClickableSelfOrParent(frame: Rect): AccessibilityNodeInfo? {
        var n: AccessibilityNodeInfo? = this
        var depth = 0
        while (n != null && depth < 5) {
            if (!n.isEnabled || !n.isVisibleToUser) return null
            if (n.isClickable) {
                val bounds = Rect()
                n.getBoundsInScreen(bounds)
                return n.takeIf { !bounds.isEmpty && bounds.width() <= frame.width() * .50f &&
                    bounds.height() <= frame.height() * .20f }
            }
            n = n.parent
            depth++
        }
        return null
    }

    // ------------------------------------------------------------------ 状态与日志

    private fun publishState(s: State, remain: Int) {
        if (state.value != s) state.value = s
        if (countdownRemain.value != remain) countdownRemain.value = remain
    }

    private fun appendLog(msg: String) {
        val line = tsFormat.format(Date()) + "  " + msg
        val updated = (logs.value + line).takeLast(MAX_LOG_ENTRIES)
        logs.value = updated
        runCatching { Prefs.saveLogs(this, updated) }
        // logcat 镜像：便于 adb 远程排查/模拟器实测（logcat -s HongGuoQingTiao）
        if (BuildConfig.DEBUG) android.util.Log.i("HongGuoQingTiao", msg)
    }
}
